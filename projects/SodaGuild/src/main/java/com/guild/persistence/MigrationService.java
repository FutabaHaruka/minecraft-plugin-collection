package com.guild.persistence;

import com.guild.core.GuildMember;
import com.guild.core.GuildName;
import com.guild.core.GuildRole;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;

/** Converts the original name-keyed v3 layout without deleting the legacy tables. */
public final class MigrationService {
    private static final String[] LEGACY_TABLES = { "guild_members", "guild_permissions", "guild_banks", "player_settings", "guilds" };
    private static final String[] V4_ONLY_TABLES = { "guild_bank_ledger", "guild_schema_history", "guild_migration_map" };
    private final DataSource dataSource;
    private final Clock clock;
    private final Path configuredSqlitePath;
    private final Path backupDirectory;
    private final List<SchemaExtension> extensions;
    private final boolean allowNewDatabase;

    public MigrationService(DataSource dataSource) { this(dataSource, Clock.systemUTC(), null); }
    public MigrationService(DataSource dataSource, Clock clock) { this(dataSource, clock, null); }
    public MigrationService(DataSource dataSource, StorageConfig config, Clock clock) {
        this(dataSource, config, clock, null);
    }
    public MigrationService(DataSource dataSource, StorageConfig config, Clock clock, Path backupDirectory) {
        this(dataSource, config, clock, backupDirectory, null);
    }
    public MigrationService(DataSource dataSource, StorageConfig config, Clock clock, Path backupDirectory,
                            Iterable<SchemaExtension> extensions) {
        this(dataSource, clock, config != null && config.getType() == StorageConfig.Type.SQLITE ? config.getSqlitePath() : null,
                backupDirectory, extensions, config == null || config.isAllowNewDatabase());
    }
    public MigrationService(DataSource dataSource, Clock clock, Path sqlitePath) {
        this(dataSource, clock, sqlitePath, null);
    }
    public MigrationService(DataSource dataSource, Clock clock, Path sqlitePath, Iterable<SchemaExtension> extensions) {
        this(dataSource, clock, sqlitePath, null, extensions, true);
    }
    private MigrationService(DataSource dataSource, Clock clock, Path sqlitePath, Path backupDirectory,
                             Iterable<SchemaExtension> extensions, boolean allowNewDatabase) {
        if (dataSource == null || clock == null) { throw new NullPointerException(dataSource == null ? "dataSource" : "clock"); }
        this.dataSource = dataSource;
        this.clock = clock;
        this.configuredSqlitePath = sqlitePath;
        this.backupDirectory = backupDirectory;
        this.extensions = copyOf(extensions);
        this.allowNewDatabase = allowNewDatabase;
    }

    private static List<SchemaExtension> copyOf(Iterable<SchemaExtension> extensions) {
        List<SchemaExtension> copy = new ArrayList<SchemaExtension>();
        if (extensions != null) {
            for (SchemaExtension extension : extensions) {
                if (extension == null) { throw new NullPointerException("extension"); }
                copy.add(extension);
            }
        }
        return copy;
    }

    public MigrationReport migrate() {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseDialect dialect = DatabaseDialect.detect(connection);
            if (!JdbcSupport.tableExists(connection, "guilds")) {
                checkForPartialSchema(connection);
                return bootstrap(connection, dialect);
            }
            if (JdbcSupport.columnExists(connection, "guilds", "guild_id")) {
                SchemaV4.ensure(connection, dialect, extensions);
                return currentReport(connection);
            }
            if (!JdbcSupport.columnExists(connection, "guilds", "name")) {
                throw new PersistenceException("guilds exists but is neither v3 nor v4");
            }
            if (dialect != DatabaseDialect.SQLITE) {
                throw new PersistenceException("Automatic v3 migration supports SQLite only. The configured "
                        + dialect.displayName() + " database has a legacy guilds(name) table. Keep it intact and verify "
                        + "the original v3 SQLite database and storage settings before continuing.");
            }
            return migrateSqlite(connection);
        } catch (SQLException exception) {
            throw new PersistenceException("Could not inspect database for migration", exception);
        }
    }

    private MigrationReport migrateSqlite(Connection connection) throws SQLException {
        long dataVersion = sqliteDataVersion(connection);
        LegacySummary legacy = precheck(connection);
        if (!legacy.conflicts.isEmpty()) {
            throw new MigrationConflictException(legacy.conflicts);
        }
        Path source = sqlitePath(connection);
        if (source == null || !Files.isRegularFile(source)) {
            throw new PersistenceException("SQLite v3 migration requires an on-disk database for backup");
        }
        if (configuredSqlitePath != null && !sameFile(source, configuredSqlitePath)) {
            throw new PersistenceException("SQLite migration database does not match the configured path: " + configuredSqlitePath);
        }
        checkpointSqlite(connection);
        Backup backup = backupSqlite(connection, source);

        connection.setAutoCommit(false);
        try {
            // Pin the read snapshot before checking the backup still represents the data to be migrated.
            long guildCount = JdbcSupport.count(connection, "guilds");
            if (sqliteDataVersion(connection) != dataVersion || guildCount != legacy.guilds) {
                throw new PersistenceException("SQLite v3 database changed during preflight or backup. Stop other writers and retry migration.");
            }
            renameLegacyTables(connection);
            SchemaV4.create(connection, DatabaseDialect.SQLITE, extensions);
            migrateRows(connection, legacy);
            validateMigratedRows(connection, legacy);
            writeHistory(connection, "migrated v3 name-keyed tables; legacy tables retained; permissions retained only in guild_permissions_v3_legacy: " + legacy.legacyOnlyPermissions);
            connection.commit();
        } catch (SQLException | RuntimeException exception) {
            rollback(connection, exception);
            throw new PersistenceException("Could not migrate legacy v3 data. " + exception.getMessage()
                    + " Pre-migration backup: " + backup.path, exception);
        }
        return new MigrationReport(true, false, legacy.guilds, legacy.members, legacy.permissions, legacy.banks,
                legacy.settings, backup.path, backup.sha256, legacy.legacyOnlyPermissions);
    }

    public MigrationReport migrateIfNecessary() { return migrate(); }

    private void checkForPartialSchema(Connection connection) throws SQLException {
        for (String table : LEGACY_TABLES) {
            if (JdbcSupport.tableExists(connection, table) || JdbcSupport.tableExists(connection, table + "_v3_legacy")) {
                throw new PersistenceException("Incomplete guild schema: guilds is missing but related tables remain. Verify the database and restore a complete backup before retrying.");
            }
        }
        for (String table : V4_ONLY_TABLES) {
            if (JdbcSupport.tableExists(connection, table)) {
                throw new PersistenceException("Incomplete guild schema: guilds is missing but " + table + " exists. Verify the database and restore a complete backup before retrying.");
            }
        }
        for (SchemaExtension extension : extensions) {
            for (String table : extension.tables()) {
                if (JdbcSupport.tableExists(connection, table)) {
                    throw new PersistenceException("Incomplete guild schema: guilds is missing but " + table + " from module '"
                            + extension.name() + "' exists. Verify the database and restore a complete backup before retrying, "
                            + "or drop that module's residue to start a deliberately empty installation.");
                }
            }
        }
    }

    private MigrationReport bootstrap(Connection connection, DatabaseDialect dialect) throws SQLException {
        if (dialect != DatabaseDialect.SQLITE && !allowNewDatabase) {
            // Changing storage.type must never start a plugin on an empty external database.
            throw new PersistenceException("The configured " + dialect.displayName() + " database has no guilds table and "
                    + "storage.initialize-empty-database is false. Restore or import a verified snapshot into this database, "
                    + "or set storage.initialize-empty-database: true only when this really is a new installation.");
        }
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SchemaV4.create(connection, dialect, extensions);
            writeHistory(connection, "created empty v4 schema");
            connection.commit();
            return new MigrationReport(true, false, 0L, 0L, 0L, 0L, 0L, null, null);
        } catch (SQLException exception) {
            rollback(connection, exception);
            throw exception;
        } finally { connection.setAutoCommit(autoCommit); }
    }

    private MigrationReport currentReport(Connection connection) throws SQLException {
        return new MigrationReport(false, true, JdbcSupport.count(connection, "guilds"), JdbcSupport.count(connection, "guild_members"),
                JdbcSupport.count(connection, "guild_permissions"), JdbcSupport.count(connection, "guild_banks"),
                JdbcSupport.count(connection, "player_settings"), null, null);
    }

    private LegacySummary precheck(Connection connection) throws SQLException {
        LegacySummary summary = new LegacySummary();
        checkLegacySchema(connection, summary);
        if (!summary.conflicts.isEmpty()) {
            return summary;
        }
        Set<String> legacyNames = new HashSet<String>();
        Map<String, String> owners = new HashMap<String, String>();
        Set<String> normalizedNames = new HashSet<String>();
        PreparedStatement guilds = connection.prepareStatement("SELECT name,owner FROM guilds");
        try {
            ResultSet rows = guilds.executeQuery();
            try {
                while (rows.next()) {
                    String legacyName = rows.getString(1);
                    summary.guilds++;
                    legacyNames.add(legacyName);
                    try {
                        GuildName name = new GuildName(legacyName);
                        if (!normalizedNames.add(name.getNormalized())) {
                            summary.conflicts.add("normalized guild-name collision: " + name.getNormalized());
                        }
                    } catch (RuntimeException exception) {
                        summary.conflicts.add("invalid guild name '" + legacyName + "': " + exception.getMessage());
                    }
                    String owner = rows.getString(2);
                    String canonicalOwner = canonicalUuid(owner);
                    if (canonicalOwner == null) {
                        summary.conflicts.add("invalid guild owner UUID for " + legacyName + ": " + owner);
                    } else {
                        owners.put(legacyName, canonicalOwner);
                    }
                }
            } finally { rows.close(); }
        } finally { guilds.close(); }

        Map<String, Set<String>> memberIds = new HashMap<String, Set<String>>();
        Map<String, Map<String, GuildRole>> memberRoles = new HashMap<String, Map<String, GuildRole>>();
        Set<String> players = new HashSet<String>();
        if (JdbcSupport.tableExists(connection, "guild_members")) {
            PreparedStatement members = connection.prepareStatement("SELECT guild_name,uuid,role FROM guild_members");
            try {
                ResultSet rows = members.executeQuery();
                try {
                    while (rows.next()) {
                        String guild = rows.getString(1), rawPlayer = rows.getString(2), role = rows.getString(3);
                        String player = canonicalUuid(rawPlayer);
                        summary.members++;
                        if (!legacyNames.contains(guild)) { summary.conflicts.add("orphan member " + rawPlayer + " references " + guild); }
                        if (player == null) {
                            summary.conflicts.add("invalid member UUID: " + rawPlayer);
                            continue;
                        }
                        if (!players.add(player)) { summary.conflicts.add("duplicate player membership: " + player); }
                        GuildRole mappedRole = null;
                        try { mappedRole = legacyRole(role); } catch (IllegalArgumentException exception) { summary.conflicts.add("invalid member role '" + role + "' for " + player); }
                        if (mappedRole == GuildRole.OWNER && owners.containsKey(guild) && !player.equals(owners.get(guild))) {
                            summary.conflicts.add("unexpected additional OWNER member " + player + " in " + guild);
                        }
                        Set<String> ids = memberIds.get(guild);
                        if (ids == null) { ids = new HashSet<String>(); memberIds.put(guild, ids); }
                        ids.add(player);
                        if (mappedRole != null) {
                            Map<String, GuildRole> roles = memberRoles.get(guild);
                            if (roles == null) { roles = new HashMap<String, GuildRole>(); memberRoles.put(guild, roles); }
                            roles.put(player, mappedRole);
                        }
                    }
                } finally { rows.close(); }
            } finally { members.close(); }
        }
        for (Map.Entry<String, String> owner : owners.entrySet()) {
            Set<String> ids = memberIds.get(owner.getKey());
            if (ids == null || !ids.contains(owner.getValue())) {
                summary.conflicts.add("guild owner is not a member: " + owner.getKey());
            } else {
                Map<String, GuildRole> roles = memberRoles.get(owner.getKey());
                if (roles == null || roles.get(owner.getValue()) != GuildRole.OWNER) {
                    summary.conflicts.add("guild owner is not an OWNER member: " + owner.getKey());
                }
            }
        }
        checkLegacyPermissions(connection, legacyNames, summary);
        if (JdbcSupport.tableExists(connection, "guild_banks")) {
            Set<String> banks = new HashSet<String>();
            try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SELECT guild_name,balance FROM guild_banks")) {
                while (rows.next()) {
                    String guild = rows.getString(1);
                    summary.banks++;
                    if (!legacyNames.contains(guild)) { summary.conflicts.add("orphan bank references " + guild); }
                    if (!banks.add(guild)) { summary.conflicts.add("duplicate bank for " + guild); }
                    if (rows.getLong(2) < 0L) { summary.conflicts.add("negative bank balance for " + guild); }
                }
            }
        }
        if (JdbcSupport.tableExists(connection, "player_settings")) {
            Set<String> settingsIds = new HashSet<String>();
            try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SELECT uuid FROM player_settings")) {
                while (rows.next()) {
                    summary.settings++;
                    String player = canonicalUuid(rows.getString(1));
                    if (player == null) { summary.conflicts.add("invalid player-settings UUID: " + rows.getString(1)); }
                    else if (!settingsIds.add(player)) { summary.conflicts.add("duplicate player settings: " + player); }
                }
            }
        }
        return summary;
    }

    private void checkLegacySchema(Connection connection, LegacySummary summary) throws SQLException {
        for (String table : LEGACY_TABLES) {
            String target = table + "_v3_legacy";
            if (sqliteObjectExists(connection, target)) { summary.conflicts.add("legacy rename target already exists: " + target); }
        }
        for (String table : V4_ONLY_TABLES) {
            if (sqliteObjectExists(connection, table)) { summary.conflicts.add("v4 schema object already exists: " + table); }
        }
        checkColumns(connection, summary, "guilds", "name,tag,tag_color,owner,level,experience,daily_experience,motd,public_guild,created_time");
        checkColumns(connection, summary, "guild_members", "guild_name,uuid,role,joined_time,total_contribution,daily_contribution,muted,muted_until,nickname");
        checkColumns(connection, summary, "guild_permissions", "guild_name,permission,level");
        checkColumns(connection, summary, "guild_banks", "guild_name,balance");
        checkColumns(connection, summary, "player_settings", "uuid,guild_invites,join_notifications");
    }

    private void checkColumns(Connection connection, LegacySummary summary, String table, String requiredColumns) throws SQLException {
        if (!JdbcSupport.tableExists(connection, table)) {
            if (sqliteObjectExists(connection, table)) { summary.conflicts.add("expected a legacy table named " + table); }
            return;
        }
        Set<String> columns = new HashSet<String>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("PRAGMA main.table_info(" + table + ")")) {
            while (rows.next()) { columns.add(rows.getString("name").toLowerCase(java.util.Locale.ROOT)); }
        }
        for (String column : requiredColumns.split(",")) {
            if (!columns.contains(column)) { summary.conflicts.add("missing legacy column " + table + "." + column); }
        }
    }

    private boolean sqliteObjectExists(Connection connection, String name) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM main.sqlite_master WHERE name=? COLLATE NOCASE AND type IN ('table','index','view')")) {
            query.setString(1, name);
            try (ResultSet rows = query.executeQuery()) { return rows.next(); }
        }
    }

    private void checkLegacyPermissions(Connection connection, Set<String> guilds, LegacySummary summary) throws SQLException {
        for (String guild : guilds) {
            summary.inviteRoles.put(guild, GuildRole.OWNER);
            summary.kickRoles.put(guild, GuildRole.ADMIN);
        }
        summary.permissions = 2L * guilds.size();
        if (!JdbcSupport.tableExists(connection, "guild_permissions")) { return; }
        Map<String, Set<String>> seen = new HashMap<String, Set<String>>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SELECT guild_name,permission,level FROM guild_permissions")) {
            while (rows.next()) {
                String guild = rows.getString(1), permission = rows.getString(2);
                if (!guilds.contains(guild)) { summary.conflicts.add("orphan permission " + permission + " references " + guild); }
                if (permission == null || permission.trim().isEmpty()) { summary.conflicts.add("empty permission key for " + guild); }
                if (!seen.computeIfAbsent(guild, key -> new HashSet<String>()).add(permission)) {
                    summary.conflicts.add("duplicate permission " + permission + " for " + guild);
                }
                GuildRole minimum = permissionRole(rows.getInt(3));
                if ("invite".equals(permission)) { summary.inviteRoles.put(guild, minimum); }
                else if ("kick".equals(permission)) { summary.kickRoles.put(guild, minimum); }
                else { summary.legacyOnlyPermissions++; }
            }
        }
    }

    private void renameLegacyTables(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            for (String table : LEGACY_TABLES) {
                if (JdbcSupport.tableExists(connection, table)) {
                    statement.execute("ALTER TABLE " + table + " RENAME TO " + table + "_v3_legacy");
                }
            }
        }
    }

    private void migrateRows(Connection connection, LegacySummary summary) throws SQLException {
        Map<String, Long> ids = new HashMap<String, Long>();
        PreparedStatement query = connection.prepareStatement("SELECT name,tag,tag_color,owner,level,experience,daily_experience,motd,public_guild,created_time FROM guilds_v3_legacy ORDER BY name");
        PreparedStatement insert = connection.prepareStatement("INSERT INTO guilds (guild_name,guild_name_plain,guild_name_normalized,guild_owner,created_at,updated_at,level,experience,daily_experience,tag,tag_color,motd,public_guild) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS);
        try {
            ResultSet rows = query.executeQuery();
            try {
                while (rows.next()) {
                    String oldName = rows.getString("name");
                    GuildName name = new GuildName(oldName);
                    long created = rows.getLong("created_time");
                    if (created <= 0L) { created = clock.millis(); }
                    insert.setString(1, name.getDisplay()); insert.setString(2, name.getPlain()); insert.setString(3, name.getNormalized());
                    insert.setString(4, canonicalUuid(rows.getString("owner"))); insert.setLong(5, created); insert.setLong(6, clock.millis());
                    insert.setInt(7, Math.max(1, rows.getInt("level"))); insert.setLong(8, Math.max(0L, rows.getLong("experience")));
                    insert.setLong(9, Math.max(0L, rows.getLong("daily_experience"))); insert.setString(10, nullToEmpty(rows.getString("tag")));
                    insert.setString(11, nullToEmpty(rows.getString("tag_color"))); insert.setString(12, nullToEmpty(rows.getString("motd")));
                    insert.setBoolean(13, rows.getBoolean("public_guild"));
                    if (insert.executeUpdate() != 1) { throw new SQLException("Unexpected guild insert count"); }
                    ResultSet keys = insert.getGeneratedKeys();
                    try { if (!keys.next()) { throw new SQLException("No generated guild id during migration"); } ids.put(oldName, Long.valueOf(keys.getLong(1))); }
                    finally { keys.close(); }
                }
            } finally { rows.close(); }
        } finally { query.close(); insert.close(); }
        for (Map.Entry<String, Long> entry : ids.entrySet()) { insertMigrationMap(connection, entry.getKey(), entry.getValue().longValue()); }
        if (JdbcSupport.tableExists(connection, "guild_members_v3_legacy")) { migrateMembers(connection, ids); }
        migratePermissions(connection, ids, summary);
        if (JdbcSupport.tableExists(connection, "guild_banks_v3_legacy")) { migrateBanks(connection, ids); }
        if (JdbcSupport.tableExists(connection, "player_settings_v3_legacy")) { migrateSettings(connection); }
    }

    private void migrateMembers(Connection connection, Map<String, Long> ids) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT guild_name,uuid,role,joined_time,total_contribution,daily_contribution,muted,muted_until,nickname FROM guild_members_v3_legacy");
             PreparedStatement insert = connection.prepareStatement("INSERT INTO guild_members (guild_id,player_uuid,role,custom_title,custom_title_format,nickname,joined_at,total_contribution,daily_contribution,muted_until) VALUES (?,?,?,?,?,?,?,?,?,?)");
             ResultSet rows = query.executeQuery()) {
            while (rows.next()) {
                insert.setLong(1, ids.get(rows.getString("guild_name")).longValue());
                insert.setString(2, canonicalUuid(rows.getString("uuid")));
                insert.setString(3, legacyRole(rows.getString("role")).name());
                insert.setString(4, null);
                insert.setString(5, "");
                insert.setString(6, rows.getString("nickname"));
                insert.setLong(7, Math.max(0L, rows.getLong("joined_time")));
                insert.setLong(8, Math.max(0L, rows.getLong("total_contribution")));
                insert.setLong(9, Math.max(0L, rows.getLong("daily_contribution")));
                long mutedUntil = rows.getLong("muted_until");
                if (!rows.getBoolean("muted")) { mutedUntil = 0L; }
                else if (mutedUntil == 0L) { mutedUntil = GuildMember.INDEFINITE_MUTE; }
                insert.setLong(10, Math.max(0L, mutedUntil));
                if (insert.executeUpdate() != 1) { throw new SQLException("Unexpected member insert count"); }
            }
        }
    }

    private void migratePermissions(Connection connection, Map<String, Long> ids, LegacySummary summary) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO guild_permissions (guild_id,permission_key,minimum_role) VALUES (?,?,?)")) {
            for (Map.Entry<String, Long> guild : ids.entrySet()) {
                long id = guild.getValue().longValue();
                insertPermission(insert, id, "INVITE", summary.inviteRoles.get(guild.getKey()));
                insertPermission(insert, id, "KICK", summary.kickRoles.get(guild.getKey()));
            }
        }
    }

    private void insertPermission(PreparedStatement insert, long guildId, String key, GuildRole minimum) throws SQLException {
        insert.setLong(1, guildId);
        insert.setString(2, key);
        insert.setString(3, minimum.name());
        if (insert.executeUpdate() != 1) { throw new SQLException("Unexpected permission insert count for " + key); }
    }

    private void migrateBanks(Connection connection, Map<String, Long> ids) throws SQLException {
        PreparedStatement query = connection.prepareStatement("SELECT guild_name,balance FROM guild_banks_v3_legacy");
        PreparedStatement insert = connection.prepareStatement("INSERT INTO guild_banks (guild_id,balance,updated_at) VALUES (?,?,?)");
        try {
            ResultSet rows = query.executeQuery();
            try { while (rows.next()) {
                insert.setLong(1, ids.get(rows.getString(1)).longValue()); insert.setLong(2, Math.max(0L, rows.getLong(2))); insert.setLong(3, clock.millis());
                if (insert.executeUpdate() != 1) { throw new SQLException("Unexpected bank insert count"); }
            }} finally { rows.close(); }
        } finally { query.close(); insert.close(); }
    }

    private void migrateSettings(Connection connection) throws SQLException {
        PreparedStatement query = connection.prepareStatement("SELECT uuid,guild_invites,join_notifications FROM player_settings_v3_legacy");
        PreparedStatement insert = connection.prepareStatement("INSERT INTO player_settings (player_uuid,guild_invites,join_notifications,updated_at) VALUES (?,?,?,?)");
        try {
            ResultSet rows = query.executeQuery();
            try { while (rows.next()) {
                insert.setString(1, canonicalUuid(rows.getString(1))); insert.setBoolean(2, rows.getBoolean(2)); insert.setBoolean(3, rows.getBoolean(3)); insert.setLong(4, clock.millis());
                if (insert.executeUpdate() != 1) { throw new SQLException("Unexpected settings insert count"); }
            }} finally { rows.close(); }
        } finally { query.close(); insert.close(); }
    }

    private void insertMigrationMap(Connection connection, String legacyName, long id) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("INSERT INTO guild_migration_map (legacy_guild_name,guild_id) VALUES (?,?)");
        try { statement.setString(1, legacyName); statement.setLong(2, id); statement.executeUpdate(); } finally { statement.close(); }
    }

    private void validateMigratedRows(Connection connection, LegacySummary legacy) throws SQLException {
        if (JdbcSupport.count(connection, "guilds") != legacy.guilds || JdbcSupport.count(connection, "guild_members") != legacy.members
                || JdbcSupport.count(connection, "guild_permissions") != legacy.permissions || JdbcSupport.count(connection, "guild_banks") != legacy.banks
                || JdbcSupport.count(connection, "player_settings") != legacy.settings || JdbcSupport.count(connection, "guild_migration_map") != legacy.guilds) {
            throw new SQLException("Migrated row counts do not match legacy data");
        }
        PreparedStatement duplicate = connection.prepareStatement("SELECT player_uuid FROM guild_members GROUP BY player_uuid HAVING COUNT(*) > 1");
        try { ResultSet rows = duplicate.executeQuery(); try { if (rows.next()) { throw new SQLException("Duplicate v4 member " + rows.getString(1)); } } finally { rows.close(); } } finally { duplicate.close(); }
        PreparedStatement owner = connection.prepareStatement("SELECT g.guild_id FROM guilds g LEFT JOIN guild_members m ON m.guild_id=g.guild_id AND m.player_uuid=g.guild_owner AND m.role='OWNER' WHERE m.player_uuid IS NULL");
        try { ResultSet rows = owner.executeQuery(); try { if (rows.next()) { throw new SQLException("Guild owner missing from migrated members: " + rows.getLong(1)); } } finally { rows.close(); } } finally { owner.close(); }
    }

    private void writeHistory(Connection connection, String detail) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("INSERT INTO guild_schema_history (schema_version,applied_at,details) VALUES (?,?,?)");
        try { statement.setInt(1, SchemaV4.VERSION); statement.setLong(2, clock.millis()); statement.setString(3, detail); statement.executeUpdate(); } finally { statement.close(); }
    }

    private void checkpointSqlite(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("PRAGMA main.wal_checkpoint(FULL)")) {
            if (!rows.next()) { throw new PersistenceException("SQLite WAL checkpoint returned no status"); }
            int busy = rows.getInt(1);
            int walPages = rows.getInt(2);
            int copiedPages = rows.getInt(3);
            if (busy != 0 || walPages != copiedPages) {
                throw new PersistenceException("SQLite WAL checkpoint incomplete (busy=" + busy + ", WAL pages=" + walPages
                        + ", checkpointed pages=" + copiedPages + "). Stop other database users and retry migration.");
            }
        }
    }

    private long sqliteDataVersion(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("PRAGMA main.data_version")) {
            if (!rows.next()) { throw new SQLException("SQLite data_version returned no value"); }
            return rows.getLong(1);
        }
    }

    private Backup backupSqlite(Connection connection, Path source) {
        Path directory = (backupDirectory == null ? source.toAbsolutePath().getParent() : backupDirectory).toAbsolutePath().normalize();
        Path temporary = null;
        try {
            Files.createDirectories(directory);
            temporary = Files.createTempFile(directory, ".guild-v3-backup-", ".tmp");
            // SQLite takes a consistent read snapshot, including committed data in WAL.
            try (PreparedStatement snapshot = connection.prepareStatement("VACUUM main INTO ?")) {
                snapshot.setString(1, temporary.toString());
                snapshot.execute();
            }
            try (FileChannel file = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                file.force(true);
            }
            String digest = sha256(temporary);
            Path target = directory.resolve(source.getFileName() + ".v3-backup-" + clock.millis() + "-" + UUID.randomUUID() + ".db");
            Files.move(temporary, target);
            return new Backup(target, digest);
        } catch (IOException | SQLException | PersistenceException exception) {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); }
                catch (IOException cleanupException) { exception.addSuppressed(cleanupException); }
            }
            throw new PersistenceException("Could not create SQLite v3 migration backup in " + directory + ": " + exception.getMessage(), exception);
        }
    }

    private Path sqlitePath(Connection connection) throws SQLException {
        Statement statement = connection.createStatement();
        try {
            ResultSet rows = statement.executeQuery("PRAGMA database_list");
            try {
                while (rows.next()) { if ("main".equals(rows.getString(2)) && rows.getString(3) != null && rows.getString(3).length() > 0) { return java.nio.file.Paths.get(rows.getString(3)); } }
                return null;
            } finally { rows.close(); }
        } finally { statement.close(); }
    }

    private static GuildRole legacyRole(String role) {
        if ("OWNER".equals(role)) { return GuildRole.OWNER; }
        // v3 only had OWNER/OFFICER/MEMBER. Preserve OFFICER as ADMIN; DEPUTY is a new v4 role.
        if ("OFFICER".equals(role) || "ADMIN".equals(role)) { return GuildRole.ADMIN; }
        if ("DEPUTY".equals(role)) { return GuildRole.DEPUTY; }
        if ("MEMBER".equals(role)) { return GuildRole.MEMBER; }
        throw new IllegalArgumentException("unknown role " + role);
    }
    // The v3 database loader used OWNER as the fallback for levels other than 1 or 2.
    private static GuildRole permissionRole(int level) { return level == 1 ? GuildRole.MEMBER : level == 2 ? GuildRole.ADMIN : GuildRole.OWNER; }

    private static String canonicalUuid(String value) {
        if (value == null) { return null; }
        try {
            String canonical = UUID.fromString(value).toString();
            return canonical.equalsIgnoreCase(value) ? canonical : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static String nullToEmpty(String value) { return value == null ? "" : value; }

    private static boolean sameFile(Path left, Path right) {
        try { return Files.isSameFile(left, right); }
        catch (IOException exception) { throw new PersistenceException("Could not verify configured SQLite database path " + right, exception); }
    }
    private static String sha256(Path path) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            InputStream input = new DigestInputStream(Files.newInputStream(path), digest);
            try { byte[] buffer = new byte[8192]; while (input.read(buffer) >= 0) { } } finally { input.close(); }
            StringBuilder hex = new StringBuilder(); for (byte value : digest.digest()) { hex.append(String.format("%02x", Integer.valueOf(value & 0xff))); } return hex.toString();
        } catch (IOException exception) { throw new PersistenceException("Could not hash SQLite migration backup", exception); }
          catch (NoSuchAlgorithmException exception) { throw new AssertionError(exception); }
    }
    private static void rollback(Connection connection, Exception ignored) { try { connection.rollback(); } catch (SQLException exception) { ignored.addSuppressed(exception); } }

    private static final class Backup {
        private final Path path;
        private final String sha256;

        private Backup(Path path, String sha256) {
            this.path = path;
            this.sha256 = sha256;
        }
    }

    private static final class LegacySummary {
        private long guilds, members, permissions, banks, settings, legacyOnlyPermissions;
        private final Map<String, GuildRole> inviteRoles = new HashMap<String, GuildRole>();
        private final Map<String, GuildRole> kickRoles = new HashMap<String, GuildRole>();
        private final List<String> conflicts = new ArrayList<String>();
    }
}

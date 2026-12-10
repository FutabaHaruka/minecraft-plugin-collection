package com.guild.persistence.snapshot;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteConfig;

import com.guild.bukkit.service.StorageManagementService;
import com.guild.persistence.StorageConfig;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** End-to-end snapshot behaviour against real SQLite databases. */
public final class SnapshotSqliteTest {
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final String OWNER_A = "11111111-1111-1111-1111-111111111111";
    private static final String OWNER_B = "22222222-2222-2222-2222-222222222222";
    private static final String MEMBER_C = "33333333-3333-3333-3333-333333333333";
    private static final String POLICY_SIGNATURE = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    private final SnapshotTables tables = SnapshotTables.standard();
    private final Clock clock = Clock.systemUTC();
    private Path root;
    private SnapshotFiles files;

    @Before
    public void setUp() throws Exception {
        root = folder.newFolder("data").toPath();
        files = SnapshotFiles.inside(root);
    }

    @Test
    public void exportsAndReloadsEveryAllowlistedTable() throws Exception {
        DataSource source = seededDatabase("source.db");
        SnapshotExporter.Result exported = exporter().export(source, files, "manual");
        assertNotNull(exported.getFileSha256());
        assertTrue(exported.getSkippedTables().contains(SnapshotTables.GUILD_ADMIN_AUDIT));
        assertEquals(2L, exported.getRowCount(SnapshotTables.GUILDS));

        String text = new String(Files.readAllBytes(exported.getFile()), UTF_8);
        assertTrue(text.contains("format: 'sodaguild-snapshot'"));
        assertTrue(text.contains("digest-sha256: '"));

        SnapshotDocument document = new SnapshotCodec(tables).read(text);
        DataSource target = emptyDatabase("target.db");

        // Without a guild schema the only actionable finding is that the schema is missing;
        // per-table "missing table" conflicts would bury it.
        SnapshotPreview beforeSchema = importer().inspect(target, document);
        assertFalse(beforeSchema.summary(), beforeSchema.isLoadable());
        assertTrue(joined(beforeSchema.getConflicts()).contains("缺少 v4 公会结构"));
        assertFalse(beforeSchema.isTargetSchemaPresent());
        assertTrue(beforeSchema.isTargetEmpty());

        new MigrationServiceForTest().bootstrap(target);
        SnapshotPreview afterSchema = importer().inspect(target, document);
        assertTrue(afterSchema.summary(), afterSchema.isLoadable());
        assertTrue(afterSchema.isTargetSchemaPresent());

        SnapshotImportResult result = importer().load(target, document);
        assertEquals(2L, result.getLoadedCounts().get(SnapshotTables.GUILDS).longValue());
        assertEquals(3L, result.getLoadedCounts().get(SnapshotTables.GUILD_MEMBERS).longValue());

        assertSameContents(source, target);
    }

    @Test
    public void previewAllowsFreshInitializableEmptyTarget() throws Exception {
        DataSource source = seededDatabase("source.db");
        StorageConfig sourceConfig = StorageConfig.sqlite(root.resolve("source.db"));
        StorageManagementService management = new StorageManagementService(root, "1.0.0");
        SnapshotExportResult exported = management.export(sourceConfig, "preview");
        Path targetPath = root.resolve("remote-empty.db");
        Files.createFile(targetPath);
        SnapshotPreview preview = management.preview(sourceConfig,
                StorageConfig.sqlite(targetPath).withAllowNewDatabase(true), exported.getFileName());
        assertTrue(preview.summary(), preview.isLoadable());
        assertTrue(joined(preview.getWarnings()).contains("允许初始化"));
        assertTrue(joined(preview.getWarnings()).contains("创建 v4 核心表"));
    }

    @Test
    public void realignsTheIdentityCounterAfterExplicitIdentifiers() throws Exception {
        DataSource source = seededDatabase("source.db");
        SnapshotDocument document = exporter().read(source.getConnection());
        DataSource target = emptyDatabase("target.db");
        new MigrationServiceForTest().bootstrap(target);
        importer().load(target, document);

        execute(target, "INSERT INTO guilds (guild_name,guild_name_plain,guild_name_normalized,guild_owner,"
                + "created_at,updated_at) VALUES ('Gamma','Gamma','gamma','" + OWNER_A + "',1,2)");
        assertEquals(Long.valueOf(3L), Long.valueOf(singleLong(target, "SELECT MAX(guild_id) FROM guilds")));
    }

    @Test
    public void refusesToLoadIntoANonEmptyTarget() throws Exception {
        DataSource source = seededDatabase("source.db");
        SnapshotDocument document = exporter().read(source.getConnection());

        DataSource target = emptyDatabase("target.db");
        new MigrationServiceForTest().bootstrap(target);
        execute(target, "INSERT INTO guilds (guild_id,guild_name,guild_name_plain,guild_name_normalized,"
                + "guild_owner,created_at,updated_at) VALUES (99,'Zeta','Zeta','zeta','" + OWNER_A + "',1,2)");

        SnapshotPreview preview = importer().inspect(target, document);
        assertFalse(preview.isLoadable());
        assertFalse(preview.isTargetEmpty());
        assertTrue(joined(preview.getConflicts()).contains("不是空库"));

        try {
            importer().load(target, document);
            fail("a non-empty target must be refused");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("空目标库"));
        }
        assertEquals(1L, singleLong(target, "SELECT COUNT(*) FROM guilds"));
    }

    @Test
    public void rollsBackWhenAnInvariantFails() throws Exception {
        DataSource source = seededDatabase("source.db");
        SnapshotDocument document = exporter().read(source.getConnection());

        // Break the "guild owner must be an OWNER member" invariant and re-sign the file.
        List<SnapshotDocument.Table> mutated = new ArrayList<SnapshotDocument.Table>();
        for (SnapshotDocument.Table table : document.getTables()) {
            if (!SnapshotTables.GUILD_MEMBERS.equals(table.getName())) {
                mutated.add(table);
                continue;
            }
            List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
            for (Map<String, Object> row : table.getRows()) {
                Map<String, Object> copy = new LinkedHashMap<String, Object>(row);
                if (OWNER_A.equals(copy.get("player_uuid"))) {
                    copy.put("role", "MEMBER");
                }
                rows.add(copy);
            }
            mutated.add(table.withRows(rows));
        }
        SnapshotDocument broken = new SnapshotDocument(SnapshotFormat.FORMAT_VERSION,
                SnapshotFormat.SCHEMA_VERSION, "1.0.0", document.getCreatedAt(), mutated,
                SnapshotCodec.digest(mutated));

        DataSource target = emptyDatabase("target.db");
        new MigrationServiceForTest().bootstrap(target);
        try {
            importer().load(target, broken);
            fail("a broken owner invariant must abort the load");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("会长"));
        }
        assertEquals(0L, singleLong(target, "SELECT COUNT(*) FROM guilds"));
        assertEquals(0L, singleLong(target, "SELECT COUNT(*) FROM guild_members"));
    }

    @Test
    public void refusesWhenTheTargetLacksATableThatCarriesRows() throws Exception {
        DataSource source = seededDatabase("source.db");
        execute(source, "CREATE TABLE guild_admin_audit (audit_key VARCHAR(36) NOT NULL UNIQUE,"
                + "created_at BIGINT NOT NULL,action VARCHAR(48) NOT NULL,guild_id BIGINT,result VARCHAR(32) NOT NULL)");
        execute(source, "INSERT INTO guild_admin_audit (audit_key,created_at,action,guild_id,result) "
                + "VALUES ('aaaaaaaa-0000-0000-0000-000000000001',1000,'SET_LEVEL',1,'SUCCESS')");

        SnapshotDocument document = exporter().read(source.getConnection());
        assertNotNull(document.table(SnapshotTables.GUILD_ADMIN_AUDIT));

        DataSource target = emptyDatabase("target.db");
        new MigrationServiceForTest().bootstrap(target);
        SnapshotPreview preview = importer().inspect(target, document);
        assertFalse(preview.isLoadable());
        assertTrue(joined(preview.getConflicts()).contains(SnapshotTables.GUILD_ADMIN_AUDIT));

        try {
            importer().load(target, document);
            fail("a missing table with rows must block the load");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains(SnapshotTables.GUILD_ADMIN_AUDIT));
        }
    }

    @Test
    public void blanksRedactedColumnsOnExport() throws Exception {
        DataSource source = seededDatabase("source.db");
        execute(source, "CREATE TABLE guild_reward_policy (policy_key VARCHAR(36) NOT NULL UNIQUE,"
                + "command_template VARCHAR(512) NOT NULL,guild_id BIGINT)");
        execute(source, "INSERT INTO guild_reward_policy (policy_key,command_template,guild_id) "
                + "VALUES ('policy-1','say %player% hi',1)");

        SnapshotTables redacting = tables.with(
                SnapshotTable.of("guild_reward_policy", "policy_key").redact("command_template"));
        SnapshotDocument document = new SnapshotExporter(redacting, clock, "1.0.0").read(source.getConnection());

        SnapshotDocument.Table policy = document.table("guild_reward_policy");
        assertNotNull(policy);
        assertEquals(Collections.singletonList("command_template"), policy.getRedacted());
        assertEquals("", policy.getRows().get(0).get("command_template"));

        String text = new SnapshotCodec(redacting).write(document);
        assertFalse("the command template must never reach the file", text.contains("say %player% hi"));
    }

    @Test
    public void mapsInProgressRewardToUncertainAndPreservesPolicySignature() throws Exception {
        DataSource source = seededDatabase("source.db");
        SnapshotDocument exported = exporter().read(source.getConnection());
        List<SnapshotDocument.Table> mutated = new ArrayList<SnapshotDocument.Table>();
        for (SnapshotDocument.Table table : exported.getTables()) {
            if (!SnapshotTables.GUILD_ACTIVITY_REWARD_ITEMS.equals(table.getName())) {
                mutated.add(table);
                continue;
            }
            List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
            for (Map<String, Object> row : table.getRows()) {
                Map<String, Object> copy = new LinkedHashMap<String, Object>(row);
                copy.put("state", "IN_PROGRESS");
                rows.add(copy);
            }
            mutated.add(table.withRows(rows));
        }
        SnapshotDocument inProgress = new SnapshotDocument(SnapshotFormat.FORMAT_VERSION,
                SnapshotFormat.SCHEMA_VERSION, "1.0.0", exported.getCreatedAt(), mutated,
                SnapshotCodec.digest(mutated));

        DataSource target = emptyDatabase("target.db");
        new MigrationServiceForTest().bootstrap(target);
        importer().load(target, inProgress);

        assertEquals("UNCERTAIN", singleText(target,
                "SELECT state FROM " + SnapshotTables.GUILD_ACTIVITY_REWARD_ITEMS + " WHERE record_id='record-1'"));
        assertEquals(POLICY_SIGNATURE, singleText(target,
                "SELECT policy_signature FROM " + SnapshotTables.GUILD_ACTIVITY_REWARD_ITEMS + " WHERE record_id='record-1'"));
    }

    @Test
    public void rejectsASnapshotEditedAfterExport() throws Exception {
        DataSource source = seededDatabase("source.db");
        SnapshotExporter.Result exported = exporter().export(source, files, "manual");
        Path file = exported.getFile();
        String text = new String(Files.readAllBytes(file), UTF_8);
        Files.write(file, text.replace("'Alpha'", "'Alpha2'").getBytes(UTF_8));

        try {
            new SnapshotCodec(tables).read(new String(Files.readAllBytes(file), UTF_8));
            fail("an edited snapshot must fail verification");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }
    }

    // ------------------------------------------------------------------ helpers

    private SnapshotExporter exporter() {
        return new SnapshotExporter(tables, clock, "1.0.0");
    }

    private SnapshotImporter importer() {
        return new SnapshotImporter(tables, clock);
    }

    private DataSource emptyDatabase(String name) {
        return dataSource(root.resolve(name));
    }

    private DataSource seededDatabase(String name) throws SQLException {
        DataSource dataSource = emptyDatabase(name);
        new MigrationServiceForTest().bootstrap(dataSource);
        execute(dataSource,
                "INSERT INTO guilds (guild_id,guild_name,guild_name_plain,guild_name_normalized,guild_owner,"
                        + "created_at,updated_at,level,experience,daily_experience,tag,tag_color,motd,public_guild) "
                        + "VALUES (1,'Alpha','Alpha','alpha','" + OWNER_A + "',1000,2000,3,120,40,'[A]','&b',"
                        + "'欢迎" + "\n" + "第二行',1)",
                "INSERT INTO guilds (guild_id,guild_name,guild_name_plain,guild_name_normalized,guild_owner,"
                        + "created_at,updated_at,level,experience,daily_experience,tag,tag_color,motd,public_guild) "
                        + "VALUES (2,'Beta','Beta','beta','" + OWNER_B + "',1100,2100,1,0,0,'','','',0)",
                "INSERT INTO guild_members (guild_id,player_uuid,role,custom_title,custom_title_format,nickname,"
                        + "joined_at,total_contribution,daily_contribution,muted_until) VALUES "
                        + "(1,'" + OWNER_A + "','OWNER',NULL,'',NULL,1000,120,40,0)",
                "INSERT INTO guild_members (guild_id,player_uuid,role,custom_title,custom_title_format,nickname,"
                        + "joined_at,total_contribution,daily_contribution,muted_until) VALUES "
                        + "(1,'" + MEMBER_C + "','MEMBER','老兵','&e','小C',1200,50,10,9000)",
                "INSERT INTO guild_members (guild_id,player_uuid,role,custom_title,custom_title_format,nickname,"
                        + "joined_at,total_contribution,daily_contribution,muted_until) VALUES "
                        + "(2,'" + OWNER_B + "','OWNER',NULL,'',NULL,1100,0,0,0)",
                "INSERT INTO guild_permissions (guild_id,permission_key,minimum_role) VALUES (1,'INVITE','OWNER')",
                "INSERT INTO guild_permissions (guild_id,permission_key,minimum_role) VALUES (1,'KICK','ADMIN')",
                "INSERT INTO guild_banks (guild_id,balance,updated_at) VALUES (1,5000,111)",
                "INSERT INTO guild_banks (guild_id,balance,updated_at) VALUES (2,0,222)",
                "INSERT INTO guild_bank_ledger (entry_id,guild_id,actor_uuid,amount,balance_after,reason,created_at) "
                        + "VALUES (1,1,'" + OWNER_A + "',1000,5000,'deposit',333)",
                "INSERT INTO player_settings (player_uuid,guild_invites,join_notifications,updated_at) "
                        + "VALUES ('" + OWNER_A + "',1,0,444)",
                "INSERT INTO player_settings (player_uuid,guild_invites,join_notifications,updated_at) "
                        + "VALUES ('" + MEMBER_C + "',0,1,555)",
                "INSERT INTO guild_activity_progress (player_uuid,activity_date,guild_id,accumulated_millis,settled_tiers,updated_at) "
                        + "VALUES ('" + OWNER_A + "','2026-01-02',1,60000,1,777)",
                "INSERT INTO guild_activity_settlements (settlement_id,player_uuid,activity_date,tier_index,guild_id,guild_experience,created_at) "
                        + "VALUES (1,'" + OWNER_A + "','2026-01-02',1,1,50,778)",
                "INSERT INTO guild_activity_reward_items (item_id,settlement_id,item_index,reward_type,player_uuid,guild_id,activity_date,tier_index,amount,reward_id,policy_signature,record_id,state,attempts,detail,created_at,updated_at) "
                        + "VALUES (1,1,0,'GUILD_EXPERIENCE','" + OWNER_A + "',1,'2026-01-02',1,50,'reward-1','"
                        + POLICY_SIGNATURE + "','record-1','PENDING',0,NULL,779,780)");
        return dataSource;
    }

    private static DataSource dataSource(Path path) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + path.toAbsolutePath());
        return dataSource;
    }

    private static void execute(DataSource dataSource, String... statements) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private static long singleLong(DataSource dataSource, String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getLong(1) : 0L;
        }
    }

    private static String singleText(DataSource dataSource, String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getString(1) : null;
        }
    }

    private static void assertSameContents(DataSource expected, DataSource actual) throws SQLException {
        for (String[] spec : new String[][] {
                { SnapshotTables.GUILDS, "guild_id" },
                { SnapshotTables.PLAYER_SETTINGS, "player_uuid" },
                { SnapshotTables.GUILD_MEMBERS, "guild_id,player_uuid" },
                { SnapshotTables.GUILD_PERMISSIONS, "guild_id,permission_key" },
                { SnapshotTables.GUILD_BANKS, "guild_id" },
                { SnapshotTables.GUILD_BANK_LEDGER, "entry_id" },
                { SnapshotTables.GUILD_ACTIVITY_PROGRESS, "player_uuid,activity_date" },
                { SnapshotTables.GUILD_ACTIVITY_SETTLEMENTS, "player_uuid,activity_date,tier_index" },
                { SnapshotTables.GUILD_ACTIVITY_REWARD_ITEMS, "record_id" } }) {
            assertEquals("table " + spec[0], dump(expected, spec[0], spec[1]), dump(actual, spec[0], spec[1]));
        }
    }

    private static List<String> dump(DataSource dataSource, String table, String orderBy) throws SQLException {
        List<String> lines = new ArrayList<String>();
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT * FROM " + table + " ORDER BY " + orderBy)) {
            ResultSetMetaData meta = rows.getMetaData();
            while (rows.next()) {
                StringBuilder line = new StringBuilder();
                for (int index = 1; index <= meta.getColumnCount(); index++) {
                    if (index > 1) {
                        line.append('|');
                    }
                    Object value = rows.getObject(index);
                    line.append(value == null ? "<null>" : String.valueOf(value));
                }
                lines.add(line.toString());
            }
        }
        return lines;
    }

    private static String joined(List<String> values) {
        StringBuilder text = new StringBuilder();
        for (String value : values) {
            text.append(value).append('\n');
        }
        return text.toString();
    }

    /** Creates the v4 schema through the same migration entry point the plugin uses. */
    private static final class MigrationServiceForTest {
        void bootstrap(DataSource dataSource) {
            try (Connection connection = dataSource.getConnection()) {
                com.guild.persistence.SchemaV4.create(connection,
                        com.guild.persistence.DatabaseDialect.SQLITE);
                com.guild.persistence.ActivitySchema.create(connection,
                        com.guild.persistence.DatabaseDialect.SQLITE);
                try (Statement statement = connection.createStatement()) {
                    statement.execute("INSERT INTO guild_schema_history (schema_version,applied_at,details) "
                            + "VALUES (" + SnapshotFormat.SCHEMA_VERSION + ",1,'test bootstrap')");
                }
            } catch (SQLException exception) {
                throw new IllegalStateException("could not bootstrap the test schema", exception);
            }
        }
    }
}

package com.guild.persistence;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildMember;
import com.guild.core.GuildName;
import com.guild.core.GuildPermissionKey;
import com.guild.core.GuildPermissionSet;
import com.guild.core.GuildRole;
import com.guild.core.MemberTitle;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

/** Identity-based persistence adapter for the Guild aggregate. */
public final class GuildRepository {
    private final DataSource dataSource;

    public GuildRepository(DataSource dataSource) {
        if (dataSource == null) {
            throw new NullPointerException("dataSource");
        }
        this.dataSource = dataSource;
    }

    public GuildId create(final Guild guild) {
        if (guild == null) {
            throw new NullPointerException("guild");
        }
        return JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<GuildId>() {
            @Override public GuildId run(Connection connection, DatabaseDialect dialect) throws SQLException {
                GuildName name = guild.getName();
                if (nameExists(connection, name.getNormalized(), -1L)) {
                    throw new DuplicateGuildNameException(name.getNormalized());
                }
                long now = System.currentTimeMillis();
                long id = insertGuild(connection, guild, dialect);
                replaceChildren(connection, new GuildId(id), guild, now, dialect, true);
                return new GuildId(id);
            }
        });
    }

    public Optional<Guild> findById(GuildId guildId) {
        if (guildId == null) {
            throw new NullPointerException("guildId");
        }
        return findSingle("SELECT guild_id FROM guilds WHERE guild_id = ?", guildId.value());
    }

    public Optional<Guild> findByName(GuildName name) {
        if (name == null) {
            throw new NullPointerException("name");
        }
        return findByNormalizedName(name.getNormalized());
    }

    public Optional<Guild> findByNormalizedName(String normalizedName) {
        if (normalizedName == null) {
            throw new NullPointerException("normalizedName");
        }
        return findSingle("SELECT guild_id FROM guilds WHERE guild_name_normalized = ?", normalizedName);
    }

    public Optional<Guild> findByPlayerId(UUID playerId) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        return findSingle("SELECT guild_id FROM guild_members WHERE player_uuid = ?", playerId.toString());
    }

    /** Saves aggregate state except display name and balance, which use dedicated operations. */
    public void save(final Guild guild) {
        if (guild == null) {
            throw new NullPointerException("guild");
        }
        JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Void>() {
            @Override public Void run(Connection connection, DatabaseDialect dialect) throws SQLException {
                GuildId id = guild.getGuildId();
                if (!sameStoredName(connection, id.value(), guild.getName())) {
                    throw new PersistenceException("Guild display name changes must use rename");
                }
                long updatedAt = guild.getUpdatedAt();
                PreparedStatement statement = connection.prepareStatement(
                        "UPDATE guilds SET guild_owner=?,level=?,experience=?,daily_experience=?,tag=?,tag_color=?,motd=?,public_guild=?,updated_at=? WHERE guild_id=?");
                try {
                    statement.setString(1, guild.getOwnerId().toString());
                    statement.setInt(2, guild.getLevel());
                    statement.setLong(3, guild.getExperience());
                    statement.setLong(4, guild.getDailyExperience());
                    statement.setString(5, guild.getTag());
                    statement.setString(6, guild.getTagColor());
                    statement.setString(7, guild.getMotd());
                    statement.setBoolean(8, guild.isPublicGuild());
                    statement.setLong(9, updatedAt);
                    statement.setLong(10, id.value());
                    if (statement.executeUpdate() != 1) {
                        throw new OptimisticLockException(id.value());
                    }
                } finally {
                    statement.close();
                }
                replaceChildren(connection, id, guild, updatedAt, dialect, false);
                return null;
            }
        });
    }

    /** Loads an immutable snapshot of every guild for startup cache construction. */
    public List<Guild> loadAll() {
        List<Guild> guilds = new ArrayList<Guild>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT guild_id FROM guilds ORDER BY guild_id");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                guilds.add(load(connection, rows.getLong(1)));
            }
            return guilds;
        } catch (SQLException exception) {
            throw new PersistenceException("Could not load guilds", exception);
        }
    }

    /** Atomically reserves the normalized name and updates only display-name columns. */
    public void rename(final GuildId guildId, final GuildName name) {
        if (guildId == null || name == null) {
            throw new NullPointerException(guildId == null ? "guildId" : "name");
        }
        JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Void>() {
            @Override public Void run(Connection connection, DatabaseDialect dialect) throws SQLException {
                if (nameExists(connection, name.getNormalized(), guildId.value())) {
                    throw new DuplicateGuildNameException(name.getNormalized());
                }
                PreparedStatement statement = connection.prepareStatement("UPDATE guilds SET guild_name=?,guild_name_plain=?,guild_name_normalized=?,updated_at=? WHERE guild_id=?");
                try {
                    statement.setString(1, name.getDisplay());
                    statement.setString(2, name.getPlain());
                    statement.setString(3, name.getNormalized());
                    statement.setLong(4, System.currentTimeMillis());
                    statement.setLong(5, guildId.value());
                    if (statement.executeUpdate() != 1) {
                        throw new OptimisticLockException(guildId.value());
                    }
                } finally {
                    statement.close();
                }
                return null;
            }
        });
    }

    public void delete(final GuildId guildId) {
        if (guildId == null) {
            throw new NullPointerException("guildId");
        }
        JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Void>() {
            @Override public Void run(Connection connection, DatabaseDialect dialect) throws SQLException {
                PreparedStatement statement = connection.prepareStatement("DELETE FROM guilds WHERE guild_id=?");
                try {
                    statement.setLong(1, guildId.value());
                    if (statement.executeUpdate() != 1) {
                        throw new OptimisticLockException(guildId.value());
                    }
                } finally {
                    statement.close();
                }
                ActivityAdminDeleteContributor.create().cancelPendingRewards(connection, guildId.value());
                return null;
            }
        });
    }

    /**
     * Adds guild experience and the contributing members' totals in one JDBC transaction.
     * This is intentionally an increment-only path rather than a full aggregate replacement,
     * so mining bursts cannot overwrite a command mutation prepared from an older cache snapshot.
     */
    public Guild addExperience(final GuildId guildId, final Map<UUID, Long> contributions) {
        if (guildId == null) {
            throw new NullPointerException("guildId");
        }
        final long total = validateExperienceContributions(contributions);
        return JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Guild>() {
            @Override public Guild run(Connection connection, DatabaseDialect dialect) throws SQLException {
                long now = System.currentTimeMillis();
                PreparedStatement guildUpdate = connection.prepareStatement(
                        "UPDATE guilds SET experience=experience+?,daily_experience=daily_experience+?,updated_at=? WHERE guild_id=?");
                try {
                    guildUpdate.setLong(1, total);
                    guildUpdate.setLong(2, total);
                    guildUpdate.setLong(3, now);
                    guildUpdate.setLong(4, guildId.value());
                    if (guildUpdate.executeUpdate() != 1) {
                        throw new OptimisticLockException(guildId.value());
                    }
                } finally {
                    guildUpdate.close();
                }

                PreparedStatement memberUpdate = connection.prepareStatement(
                        "UPDATE guild_members SET total_contribution=total_contribution+?,daily_contribution=daily_contribution+? "
                                + "WHERE guild_id=? AND player_uuid=?");
                try {
                    for (Map.Entry<UUID, Long> entry : contributions.entrySet()) {
                        long amount = entry.getValue().longValue();
                        memberUpdate.setLong(1, amount);
                        memberUpdate.setLong(2, amount);
                        memberUpdate.setLong(3, guildId.value());
                        memberUpdate.setString(4, entry.getKey().toString());
                        memberUpdate.addBatch();
                    }
                    memberUpdate.executeBatch();
                } finally {
                    memberUpdate.close();
                }
                return load(connection, guildId.value());
            }
        });
    }

    private Optional<Guild> findSingle(String sql, Object value) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            if (value instanceof Long) {
                statement.setLong(1, ((Long) value).longValue());
            } else {
                statement.setString(1, String.valueOf(value));
            }
            ResultSet result = statement.executeQuery();
            try {
                if (!result.next()) {
                    return Optional.empty();
                }
                return Optional.of(load(connection, result.getLong(1)));
            } finally {
                result.close();
            }
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read guild", exception);
        }
    }

    private Guild load(Connection connection, long guildId) throws SQLException {
        PreparedStatement guildStatement = connection.prepareStatement("SELECT * FROM guilds WHERE guild_id=?");
        try {
            guildStatement.setLong(1, guildId);
            ResultSet guildRow = guildStatement.executeQuery();
            try {
                if (!guildRow.next()) {
                    throw new OptimisticLockException(guildId);
                }
                GuildName name = new GuildName(guildRow.getString("guild_name"));
                UUID owner = UUID.fromString(guildRow.getString("guild_owner"));
                List<GuildMember> members = loadMembers(connection, guildId);
                Map<GuildPermissionKey, GuildRole> permissions = loadPermissions(connection, guildId);
                long balance = loadBalance(connection, guildId);
                return new Guild(new GuildId(guildId), name, owner, nullable(guildRow.getString("tag")),
                        nullable(guildRow.getString("tag_color")),
                        Math.max(Guild.MIN_LEVEL, guildRow.getInt("level")), Math.max(0L, guildRow.getLong("experience")),
                        Math.max(0L, guildRow.getLong("daily_experience")), nullable(guildRow.getString("motd")),
                        guildRow.getBoolean("public_guild"), Math.max(0L, balance), Math.max(0L, guildRow.getLong("created_at")),
                        Math.max(0L, guildRow.getLong("updated_at")), new GuildPermissionSet(permissions), members);
            } finally {
                guildRow.close();
            }
        } finally {
            guildStatement.close();
        }
    }

    private List<GuildMember> loadMembers(Connection connection, long guildId) throws SQLException {
        List<GuildMember> members = new ArrayList<GuildMember>();
        PreparedStatement statement = connection.prepareStatement("SELECT * FROM guild_members WHERE guild_id=? ORDER BY joined_at,player_uuid");
        try {
            statement.setLong(1, guildId);
            ResultSet result = statement.executeQuery();
            try {
                while (result.next()) {
                    String text = result.getString("custom_title");
                    String format = nullable(result.getString("custom_title_format"));
                    MemberTitle title = text == null && format.length() == 0 ? MemberTitle.defaultTitle() : new MemberTitle(text, format);
                    members.add(new GuildMember(UUID.fromString(result.getString("player_uuid")),
                            GuildRole.valueOf(result.getString("role")), title, result.getString("nickname"),
                            Instant.ofEpochMilli(result.getLong("joined_at")), Math.max(0L, result.getLong("total_contribution")),
                            Math.max(0L, result.getLong("daily_contribution")), Math.max(0L, result.getLong("muted_until"))));
                }
            } finally {
                result.close();
            }
        } finally {
            statement.close();
        }
        return members;
    }

    private Map<GuildPermissionKey, GuildRole> loadPermissions(Connection connection, long guildId) throws SQLException {
        Map<GuildPermissionKey, GuildRole> result = new EnumMap<GuildPermissionKey, GuildRole>(GuildPermissionKey.class);
        PreparedStatement statement = connection.prepareStatement("SELECT permission_key,minimum_role FROM guild_permissions WHERE guild_id=?");
        try {
            statement.setLong(1, guildId);
            ResultSet rows = statement.executeQuery();
            try {
                while (rows.next()) {
                    try {
                        result.put(GuildPermissionKey.valueOf(rows.getString(1)), GuildRole.valueOf(rows.getString(2)));
                    } catch (IllegalArgumentException ignored) {
                        // Unknown historic permissions remain in storage but are not part of the core model.
                    }
                }
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
        return result;
    }

    private long loadBalance(Connection connection, long guildId) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("SELECT balance FROM guild_banks WHERE guild_id=?");
        try {
            statement.setLong(1, guildId);
            ResultSet result = statement.executeQuery();
            try { return result.next() ? result.getLong(1) : 0L; } finally { result.close(); }
        } finally { statement.close(); }
    }

    private long insertGuild(final Connection connection, final Guild guild, DatabaseDialect dialect) throws SQLException {
        final GuildName name = guild.getName();
        return JdbcSupport.insertReturningId(connection, dialect,
                "INSERT INTO guilds (guild_name,guild_name_plain,guild_name_normalized,guild_owner,created_at,updated_at,level,experience,daily_experience,tag,tag_color,motd,public_guild) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                "guild_id", new JdbcSupport.Binder() {
                    @Override public void bind(PreparedStatement statement) throws SQLException {
                        statement.setString(1, name.getDisplay());
                        statement.setString(2, name.getPlain());
                        statement.setString(3, name.getNormalized());
                        statement.setString(4, guild.getOwnerId().toString());
                        statement.setLong(5, guild.getCreatedAt());
                        statement.setLong(6, guild.getUpdatedAt());
                        statement.setInt(7, guild.getLevel());
                        statement.setLong(8, guild.getExperience());
                        statement.setLong(9, guild.getDailyExperience());
                        statement.setString(10, guild.getTag());
                        statement.setString(11, guild.getTagColor());
                        statement.setString(12, guild.getMotd());
                        statement.setBoolean(13, guild.isPublicGuild());
                    }
                });
    }

    private void replaceChildren(Connection connection, GuildId guildId, Guild guild, long now, DatabaseDialect dialect, boolean creating) throws SQLException {
        for (GuildMember member : guild.getMemberList()) {
            ensurePlayerIsAvailable(connection, member.getPlayerId(), guildId.value());
        }
        if (!creating) {
            deleteByGuildId(connection, "guild_members", guildId.value());
        }
        insertMembers(connection, guildId, guild);
        savePermissions(connection, guildId, guild.getPermissions());
        if (!creating) { return; }
        PreparedStatement bank = connection.prepareStatement(dialect.upsertBankSql());
        try {
            bank.setLong(1, guildId.value());
            bank.setLong(2, guild.getBankBalance());
            bank.setLong(3, now);
            if (bank.executeUpdate() != 1 && dialect.expectsSingleRowUpsertCount()) {
                throw new SQLException("Unexpected bank upsert row count");
            }
        } finally { bank.close(); }
    }

    private void insertMembers(Connection connection, GuildId guildId, Guild guild) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("INSERT INTO guild_members (guild_id,player_uuid,role,custom_title,custom_title_format,nickname,joined_at,total_contribution,daily_contribution,muted_until) VALUES (?,?,?,?,?,?,?,?,?,?)");
        try {
            for (GuildMember member : guild.getMemberList()) {
                MemberTitle title = member.getCustomTitle();
                statement.setLong(1, guildId.value());
                statement.setString(2, member.getPlayerId().toString());
                statement.setString(3, member.getRole().name());
                statement.setString(4, title.getCustomText());
                statement.setString(5, title.getFormatting());
                statement.setString(6, member.getNickname());
                statement.setLong(7, member.getJoinedAt().toEpochMilli());
                statement.setLong(8, member.getContribution());
                statement.setLong(9, member.getDailyContribution());
                statement.setLong(10, member.getMutedUntilEpochMillis());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Member insert affected an unexpected number of rows");
                }
            }
        } finally { statement.close(); }
    }

    private void savePermissions(Connection connection, GuildId guildId, GuildPermissionSet permissions) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("DELETE FROM guild_permissions WHERE guild_id=? AND permission_key=?");
        try {
            for (Map.Entry<GuildPermissionKey, GuildRole> entry : permissions.asMap().entrySet()) {
                statement.setLong(1, guildId.value());
                statement.setString(2, entry.getKey().name());
                statement.addBatch();
            }
            statement.executeBatch();
        } finally { statement.close(); }
        PreparedStatement insert = connection.prepareStatement("INSERT INTO guild_permissions (guild_id,permission_key,minimum_role) VALUES (?,?,?)");
        try {
            for (Map.Entry<GuildPermissionKey, GuildRole> entry : permissions.asMap().entrySet()) {
                insert.setLong(1, guildId.value());
                insert.setString(2, entry.getKey().name());
                insert.setString(3, entry.getValue().name());
                insert.addBatch();
            }
            insert.executeBatch();
        } finally { insert.close(); }
    }

    private boolean nameExists(Connection connection, String normalized, long ignoredId) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("SELECT guild_id FROM guilds WHERE guild_name_normalized=?");
        try {
            statement.setString(1, normalized);
            ResultSet result = statement.executeQuery();
            try { return result.next() && result.getLong(1) != ignoredId; } finally { result.close(); }
        } finally { statement.close(); }
    }

    private boolean sameStoredName(Connection connection, long id, GuildName name) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("SELECT guild_name_normalized FROM guilds WHERE guild_id=?");
        try {
            statement.setLong(1, id);
            ResultSet result = statement.executeQuery();
            try { return result.next() && name.getNormalized().equals(result.getString(1)); } finally { result.close(); }
        } finally { statement.close(); }
    }

    private void ensurePlayerIsAvailable(Connection connection, UUID playerId, long guildId) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("SELECT guild_id FROM guild_members WHERE player_uuid=? AND guild_id<>?");
        try {
            statement.setString(1, playerId.toString());
            statement.setLong(2, guildId);
            ResultSet result = statement.executeQuery();
            try {
                if (result.next()) {
                    throw new PersistenceException("Player already belongs to guild " + result.getLong(1));
                }
            } finally { result.close(); }
        } finally { statement.close(); }
    }

    private void deleteByGuildId(Connection connection, String table, long guildId) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("DELETE FROM " + table + " WHERE guild_id=?");
        try { statement.setLong(1, guildId); statement.executeUpdate(); } finally { statement.close(); }
    }

    private static long validateExperienceContributions(Map<UUID, Long> contributions) {
        if (contributions == null || contributions.isEmpty()) {
            throw new IllegalArgumentException("contributions must not be empty");
        }
        long total = 0L;
        for (Map.Entry<UUID, Long> entry : contributions.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().longValue() <= 0L) {
                throw new IllegalArgumentException("contributions must contain positive UUID amounts");
            }
            try {
                total = Math.addExact(total, entry.getValue().longValue());
            } catch (ArithmeticException exception) {
                throw new IllegalArgumentException("experience increment overflows long", exception);
            }
        }
        return total;
    }

    private static String nullable(String value) { return value == null ? "" : value; }
}

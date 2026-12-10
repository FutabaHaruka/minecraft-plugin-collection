package com.guild.persistence;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;
import com.guild.core.GuildRole;
import com.guild.core.MemberTitle;

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * JDBC implementation of {@link AdminStore}.
 *
 * <p>Design rules this class keeps:</p>
 * <ul>
 *   <li>One transaction per administrative action: the row lock, the {@code updated_at}
 *       precondition, the data change and the audit insert commit together or not at all.</li>
 *   <li>The transaction never touches the economy. A deleted guild's bank balance is archived in
 *       the deletion snapshot, not paid out to anyone.</li>
 *   <li>The deletion snapshot archives the related rows as a bounded, deterministic text payload
 *       with a SHA-256 over exactly the stored text, so the archive can be re-verified later
 *       without a parser in the write path.</li>
 *   <li>After the delete the transaction verifies that no related row survived. A leftover row
 *       rolls the whole action back instead of leaving a half-deleted guild.</li>
 * </ul>
 *
 * <p>The data source is supplied lazily so the caller can wire this store before the connection
 * pool is opened. The admin tables are created by {@link AdminSchema}, which is also registered as
 * a {@link SchemaExtension} during migration; {@link #ensureSchema()} covers a database that was
 * migrated before the extension was registered.</p>
 */
public final class JdbcAdminStore implements AdminStore {
    /** Upper bound for the bounded administrator listing queries. */
    public static final int MAX_LIST_LIMIT = 500;

    /** Hard safety bound for an administrative level write; the configured ceiling is lower. */
    public static final int MAX_ADMIN_LEVEL = 1000;

    /** Maximum characters stored in one deletion payload, sized for MySQL's TEXT column. */
    public static final int MAX_PAYLOAD_CHARS = 16000;

    /** Maximum number of member rows archived in one deletion payload. */
    public static final int MAX_PAYLOAD_MEMBERS = 200;

    /** Maximum number of permission rows archived in one deletion payload. */
    public static final int MAX_PAYLOAD_PERMISSIONS = 100;

    /** Maximum number of bank ledger rows archived in one deletion payload. */
    public static final int MAX_PAYLOAD_LEDGER_ROWS = 100;

    private static final int MAX_PAYLOAD_LINE_CHARS = 1024;
    private static final int TRUNCATION_RESERVE = 96;
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final Logger LOG = Logger.getLogger(JdbcAdminStore.class.getName());

    /** Related tables that must be empty after a guild delete, in deletion order. */
    private static final String[] DELETED_TABLES = {
            "guild_bank_ledger", "guild_banks", "guild_permissions", "guild_members", "guild_migration_map"
    };

    private final Supplier<DataSource> dataSources;
    private final boolean allowSchemaCreation;
    private volatile DataSource resolvedDataSource;
    private volatile GuildRepository guildRepository;
    private volatile boolean schemaReady;

    public JdbcAdminStore(DataSource dataSource) {
        this(constant(dataSource), true);
    }

    /**
     * @param dataSources supplies the connection pool, which may not be open yet; the value is
     *                    resolved on first use and cached.
     *                    <p>The admin tables are expected to exist, because they are created by
     *                    {@link AdminSchema#extension()} during migration. A store built this way
     *                    never creates them behind the configuration's back; use
     *                    {@link #JdbcAdminStore(Supplier, boolean)} to allow that.</p>
     */
    public JdbcAdminStore(Supplier<DataSource> dataSources) {
        this(dataSources, false);
    }

    /**
     * @param allowSchemaCreation whether a missing admin table may be created on first use. Keep it
     *                            {@code false} when automatic migration is disabled: a silent
     *                            {@code CREATE TABLE} would then contradict the operator's choice.
     */
    public JdbcAdminStore(Supplier<DataSource> dataSources, boolean allowSchemaCreation) {
        if (dataSources == null) {
            throw new NullPointerException("dataSources");
        }
        this.dataSources = dataSources;
        this.allowSchemaCreation = allowSchemaCreation;
    }

    private static Supplier<DataSource> constant(final DataSource dataSource) {
        if (dataSource == null) {
            throw new NullPointerException("dataSource");
        }
        return new Supplier<DataSource>() {
            @Override public DataSource get() { return dataSource; }
        };
    }

    // ------------------------------------------------------------------ schema

    @Override
    public void ensureSchema() {
        DataSource dataSource = dataSource();
        try (Connection connection = dataSource.getConnection()) {
            AdminSchema.createSchema(connection, DatabaseDialect.detect(connection));
            schemaReady = true;
        } catch (SQLException exception) {
            throw new PersistenceException("Could not create the administrative schema", exception);
        }
    }

    @Override
    public boolean isAvailable() {
        if (schemaReady) {
            return true;
        }
        try (Connection connection = dataSource().getConnection()) {
            if (AdminSchema.isPresent(connection)) {
                schemaReady = true;
                return true;
            }
            return false;
        } catch (SQLException | RuntimeException failure) {
            LOG.log(Level.FINE, "管理存储可用性检查失败", failure);
            return false;
        }
    }

    /** Human-readable reason the store is not usable yet, or an empty string when it is. */
    public String diagnoseAvailability() {
        if (isAvailable()) {
            return "";
        }
        try (Connection connection = dataSource().getConnection()) {
            return "管理数据表缺失：" + AdminSchema.missingTables(connection)
                    + (allowSchemaCreation ? "（允许自动建表，首次写入时会补齐）" : "（当前配置禁止自动建表）");
        } catch (SQLException | RuntimeException failure) {
            return "无法检查管理数据表结构：" + failure.getClass().getSimpleName();
        }
    }

    /**
     * Verifies the tables exist before a read or write. Creating them lazily is only allowed when
     * the caller opted in, so a read-only or migration-disabled deployment cannot be changed by
     * an administrative write.
     */
    private void requireSchema() {
        if (schemaReady) {
            return;
        }
        synchronized (this) {
            if (schemaReady) {
                return;
            }
            try (Connection connection = dataSource().getConnection()) {
                if (AdminSchema.isPresent(connection)) {
                    schemaReady = true;
                    return;
                }
                if (!allowSchemaCreation) {
                    throw new PersistenceException("管理数据表缺失，且当前配置不允许自动建表：" + AdminSchema.missingTables(connection));
                }
                AdminSchema.createSchema(connection, DatabaseDialect.detect(connection));
                schemaReady = true;
            } catch (SQLException exception) {
                throw new PersistenceException("无法检查或创建管理数据表", exception);
            }
        }
    }

    private DataSource dataSource() {
        DataSource current = resolvedDataSource;
        if (current != null) {
            return current;
        }
        DataSource supplied = dataSources.get();
        if (supplied == null) {
            throw new PersistenceException("公会管理存储尚未初始化。");
        }
        resolvedDataSource = supplied;
        return supplied;
    }

    private GuildRepository guildRepository() {
        GuildRepository current = guildRepository;
        if (current != null) {
            return current;
        }
        GuildRepository created = new GuildRepository(dataSource());
        guildRepository = created;
        return created;
    }

    // ------------------------------------------------------------------ audit

    @Override
    public void recordAudit(final AdminAuditEntry entry) {
        if (entry == null) {
            throw new NullPointerException("entry");
        }
        requireSchema();
        JdbcSupport.inTransaction(dataSource(), new JdbcSupport.Transaction<Void>() {
            @Override public Void run(Connection connection, DatabaseDialect dialect) throws SQLException {
                insertAudit(connection, entry);
                return null;
            }
        });
    }

    // ------------------------------------------------------------------ level and experience

    @Override
    public Guild setLevel(final long guildId, final int level, final long expectedUpdatedAt, final AdminAuditEntry audit) {
        requireLevel(level);
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                if (row.level == level) {
                    return;
                }
                update(connection, "UPDATE guilds SET level=?,updated_at=? WHERE guild_id=?",
                        Integer.valueOf(level), Long.valueOf(next), Long.valueOf(guildId));
            }
        });
    }

    @Override
    public Guild setExperience(final long guildId, final long experience, final long expectedUpdatedAt,
                               final AdminAuditEntry audit) {
        requireExperience(experience);
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                if (row.experience == experience) {
                    return;
                }
                update(connection, "UPDATE guilds SET experience=?,updated_at=? WHERE guild_id=?",
                        Long.valueOf(experience), Long.valueOf(next), Long.valueOf(guildId));
            }
        });
    }

    @Override
    public Guild adjustExperience(final long guildId, final long delta, final long expectedUpdatedAt,
                                  final AdminAuditEntry audit) {
        if (delta == 0L) {
            throw new IllegalArgumentException("经验调整量不能为 0。");
        }
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                long adjusted;
                try {
                    adjusted = Math.addExact(row.experience, delta);
                } catch (ArithmeticException overflow) {
                    throw new IllegalArgumentException("经验调整后超出可存储范围。", overflow);
                }
                if (adjusted < 0L) {
                    throw new IllegalArgumentException("公会当前经验为 " + row.experience
                            + "，减去 " + (-delta) + " 会低于 0，已取消。");
                }
                update(connection, "UPDATE guilds SET experience=?,updated_at=? WHERE guild_id=?",
                        Long.valueOf(adjusted), Long.valueOf(next), Long.valueOf(guildId));
            }
        });
    }

    @Override
    public Guild setLevelAndExperience(final long guildId, final int level, final long experience,
                                       final long expectedUpdatedAt, final AdminAuditEntry audit) {
        requireLevel(level);
        requireExperience(experience);
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                if (row.level == level && row.experience == experience) {
                    return;
                }
                update(connection, "UPDATE guilds SET level=?,experience=?,updated_at=? WHERE guild_id=?",
                        Integer.valueOf(level), Long.valueOf(experience), Long.valueOf(next), Long.valueOf(guildId));
            }
        });
    }

    // ------------------------------------------------------------------ profile

    @Override
    public Guild setName(final long guildId, final GuildName name, final long expectedUpdatedAt,
                         final AdminAuditEntry audit) {
        if (name == null) {
            throw new NullPointerException("name");
        }
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                if (name.getNormalized().equals(normalize(row.guildName))) {
                    return;
                }
                if (nameOwner(connection, name.getNormalized()) != guildId) {
                    throw new DuplicateGuildNameException(name.getNormalized());
                }
                update(connection, "UPDATE guilds SET guild_name=?,guild_name_plain=?,guild_name_normalized=?,"
                                + "updated_at=? WHERE guild_id=?",
                        name.getDisplay(), name.getPlain(), name.getNormalized(), Long.valueOf(next),
                        Long.valueOf(guildId));
            }
        });
    }

    @Override
    public Guild setProfile(final long guildId, final String tag, final String tagColor, final String motd,
                            final Boolean publicGuild, final long expectedUpdatedAt, final AdminAuditEntry audit) {
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                StringBuilder assignments = new StringBuilder();
                List<Object> arguments = new ArrayList<Object>();
                if (tag != null) {
                    assignments.append("tag=?,");
                    arguments.add(tag);
                }
                if (tagColor != null) {
                    assignments.append("tag_color=?,");
                    arguments.add(tagColor);
                }
                if (motd != null) {
                    assignments.append("motd=?,");
                    arguments.add(motd);
                }
                if (publicGuild != null) {
                    assignments.append("public_guild=?,");
                    arguments.add(publicGuild);
                }
                if (arguments.isEmpty()) {
                    return;
                }
                assignments.append("updated_at=?");
                arguments.add(Long.valueOf(next));
                arguments.add(Long.valueOf(guildId));
                update(connection, "UPDATE guilds SET " + assignments + " WHERE guild_id=?",
                        arguments.toArray(new Object[arguments.size()]));
            }
        });
    }

    // ------------------------------------------------------------------ members

    @Override
    public Guild setMemberRole(final long guildId, final UUID playerId, final GuildRole role,
                               final long expectedUpdatedAt, final AdminAuditEntry audit) {
        requirePlayer(playerId);
        if (role == null) {
            throw new NullPointerException("role");
        }
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                if (role == GuildRole.OWNER) {
                    transferTo(connection, guildId, row.ownerId, playerId, next);
                    return;
                }
                if (row.ownerId.equals(playerId.toString())) {
                    throw new IllegalArgumentException("会长职位只能通过转让会长变更。");
                }
                requireMember(connection, guildId, playerId);
                update(connection, "UPDATE guild_members SET role=? WHERE guild_id=? AND player_uuid=?",
                        role.name(), Long.valueOf(guildId), playerId.toString());
                touchGuild(connection, guildId, next);
            }
        });
    }

    @Override
    public Guild removeMember(final long guildId, final UUID playerId, final long expectedUpdatedAt,
                              final AdminAuditEntry audit) {
        requirePlayer(playerId);
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                if (row.ownerId.equals(playerId.toString())) {
                    throw new IllegalArgumentException("不能移除会长，请先转让会长。");
                }
                requireMember(connection, guildId, playerId);
                update(connection, "DELETE FROM guild_members WHERE guild_id=? AND player_uuid=?",
                        Long.valueOf(guildId), playerId.toString());
                touchGuild(connection, guildId, next);
            }
        });
    }

    @Override
    public Guild transferOwnership(final long guildId, final UUID newOwnerId, final long expectedUpdatedAt,
                                   final AdminAuditEntry audit) {
        requirePlayer(newOwnerId);
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                transferTo(connection, guildId, row.ownerId, newOwnerId, next);
            }
        });
    }

    @Override
    public Guild setMemberTitle(final long guildId, final UUID playerId, final MemberTitle title,
                                final long expectedUpdatedAt, final AdminAuditEntry audit) {
        requirePlayer(playerId);
        if (title == null) {
            throw new NullPointerException("title");
        }
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                requireMember(connection, guildId, playerId);
                update(connection, "UPDATE guild_members SET custom_title=?,custom_title_format=? "
                                + "WHERE guild_id=? AND player_uuid=?",
                        title.getCustomText(), title.getFormatting(), Long.valueOf(guildId), playerId.toString());
                touchGuild(connection, guildId, next);
            }
        });
    }

    @Override
    public Guild setMemberNickname(final long guildId, final UUID playerId, final String nickname,
                                   final long expectedUpdatedAt, final AdminAuditEntry audit) {
        requirePlayer(playerId);
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                requireMember(connection, guildId, playerId);
                update(connection, "UPDATE guild_members SET nickname=? WHERE guild_id=? AND player_uuid=?",
                        nickname == null ? "" : nickname, Long.valueOf(guildId), playerId.toString());
                touchGuild(connection, guildId, next);
            }
        });
    }

    @Override
    public Guild setMemberMutedUntil(final long guildId, final UUID playerId, final long mutedUntilEpochMillis,
                                     final long expectedUpdatedAt, final AdminAuditEntry audit) {
        requirePlayer(playerId);
        if (mutedUntilEpochMillis < 0L) {
            throw new IllegalArgumentException("禁言截止时间不能为负数。");
        }
        final long next = nextUpdatedAt(expectedUpdatedAt);
        return applyAndReload(guildId, expectedUpdatedAt, audit, new GuildMutation() {
            @Override public void apply(Connection connection, LockedGuild row) throws SQLException {
                requireMember(connection, guildId, playerId);
                update(connection, "UPDATE guild_members SET muted_until=? WHERE guild_id=? AND player_uuid=?",
                        Long.valueOf(mutedUntilEpochMillis), Long.valueOf(guildId), playerId.toString());
                touchGuild(connection, guildId, next);
            }
        });
    }

    // ------------------------------------------------------------------ delete

    @Override
    public GuildDeletionSnapshot deleteGuild(final long guildId, final long expectedUpdatedAt,
                                             final AdminAuditEntry audit, final UUID actorId,
                                             final String actorName, final String reason,
                                             final AdminGuildDeleteContributor contributor) {
        requireSchema();
        requireAudit(audit, guildId);
        return JdbcSupport.inTransaction(dataSource(), new JdbcSupport.Transaction<GuildDeletionSnapshot>() {
            @Override public GuildDeletionSnapshot run(Connection connection, DatabaseDialect dialect) throws SQLException {
                LockedGuild row = lockGuild(connection, dialect, guildId);
                if (row.updatedAt != expectedUpdatedAt) {
                    throw AdminPreconditionException.stale(guildId);
                }
                long deletedAt = System.currentTimeMillis();
                int memberCount = Math.toIntExact(count(connection,
                        "SELECT COUNT(*) FROM guild_members WHERE guild_id=?", guildId));
                long bankBalance = bankBalance(connection, guildId);
                // Count first, then cancel, so the snapshot records both what the administrator was
                // shown and what actually happened inside this transaction.
                int pendingRewards = contributor == null ? 0 : contributor.countPendingRewards(connection, guildId);
                int cancelledRewards = contributor == null ? 0 : contributor.cancelPendingRewards(connection, guildId);

                List<String> lines = new ArrayList<String>();
                describeGuild(lines, row, deletedAt, memberCount, bankBalance, pendingRewards, cancelledRewards,
                        actorId, actorName, reason);
                describeRelated(connection, guildId, lines);
                if (contributor != null) {
                    contributor.describe(connection, guildId, lines);
                }
                String payload = boundPayload(lines);
                String payloadSha256 = sha256Hex(payload);

                deleteRelated(connection, guildId);
                verifyDeleted(connection, guildId);
                insertAudit(connection, audit);
                String snapshotKey = UUID.randomUUID().toString();
                insertSnapshot(connection, new GuildDeletionSnapshot(snapshotKey, deletedAt, guildId, row.guildName,
                        actorId, actorName, bound(reason, AdminAuditEntry.MAX_TEXT), memberCount, bankBalance,
                        pendingRewards, audit.getAuditKey(), payload, payloadSha256));
                return new GuildDeletionSnapshot(snapshotKey, deletedAt, guildId, row.guildName, actorId, actorName,
                        bound(reason, AdminAuditEntry.MAX_TEXT), memberCount, bankBalance, pendingRewards,
                        audit.getAuditKey(), payload, payloadSha256);
            }
        });
    }

    private void describeGuild(List<String> lines, LockedGuild row, long deletedAt, int memberCount,
                               long bankBalance, int pendingRewards, int cancelledRewards, UUID actorId,
                               String actorName, String reason) {
        lines.add("deletion snapshot v1");
        lines.add("guild_id=" + row.guildId);
        lines.add("guild_name=" + escape(row.guildName));
        lines.add("owner_uuid=" + row.ownerId);
        lines.add("level=" + row.level);
        lines.add("experience=" + row.experience);
        lines.add("tag=" + escape(row.tag));
        lines.add("tag_color=" + escape(row.tagColor));
        lines.add("motd=" + escape(row.motd));
        lines.add("public_guild=" + row.publicGuild);
        lines.add("updated_at=" + row.updatedAt);
        lines.add("deleted_at=" + deletedAt);
        lines.add("member_count=" + memberCount);
        lines.add("bank_balance=" + bankBalance);
        lines.add("pending_rewards=" + pendingRewards);
        lines.add("cancelled_rewards=" + cancelledRewards);
        lines.add("actor_uuid=" + (actorId == null ? "" : actorId.toString()));
        lines.add("actor_name=" + escape(actorName));
        lines.add("reason=" + escape(reason));
    }

    /** Archives the related rows in a stable order; every section is bounded. */
    private void describeRelated(Connection connection, long guildId, List<String> lines) throws SQLException {
        List<String> members = new ArrayList<String>();
        PreparedStatement memberStatement = connection.prepareStatement(
                "SELECT player_uuid,role,total_contribution,daily_contribution,joined_at,muted_until "
                        + "FROM guild_members WHERE guild_id=? ORDER BY joined_at,player_uuid LIMIT ?");
        try {
            memberStatement.setLong(1, guildId);
            memberStatement.setInt(2, MAX_PAYLOAD_MEMBERS + 1);
            ResultSet rows = memberStatement.executeQuery();
            try {
                while (rows.next()) {
                    members.add("member uuid=" + rows.getString(1) + " role=" + rows.getString(2)
                            + " contribution=" + rows.getLong(3) + " daily_contribution=" + rows.getLong(4)
                            + " joined_at=" + rows.getLong(5) + " muted_until=" + rows.getLong(6));
                }
            } finally {
                rows.close();
            }
        } finally {
            memberStatement.close();
        }
        appendBounded(lines, "member", members, MAX_PAYLOAD_MEMBERS);

        List<String> permissions = new ArrayList<String>();
        PreparedStatement permissionStatement = connection.prepareStatement(
                "SELECT permission_key,minimum_role FROM guild_permissions WHERE guild_id=? "
                        + "ORDER BY permission_key LIMIT ?");
        try {
            permissionStatement.setLong(1, guildId);
            permissionStatement.setInt(2, MAX_PAYLOAD_PERMISSIONS + 1);
            ResultSet rows = permissionStatement.executeQuery();
            try {
                while (rows.next()) {
                    permissions.add("permission key=" + rows.getString(1) + " minimum_role=" + rows.getString(2));
                }
            } finally {
                rows.close();
            }
        } finally {
            permissionStatement.close();
        }
        appendBounded(lines, "permission", permissions, MAX_PAYLOAD_PERMISSIONS);

        List<String> ledger = new ArrayList<String>();
        PreparedStatement ledgerStatement = connection.prepareStatement(
                "SELECT entry_id,actor_uuid,amount,balance_after,reason,created_at FROM guild_bank_ledger "
                        + "WHERE guild_id=? ORDER BY entry_id DESC LIMIT ?");
        try {
            ledgerStatement.setLong(1, guildId);
            ledgerStatement.setInt(2, MAX_PAYLOAD_LEDGER_ROWS + 1);
            ResultSet rows = ledgerStatement.executeQuery();
            try {
                while (rows.next()) {
                    ledger.add("bank_ledger entry_id=" + rows.getLong(1) + " actor_uuid=" + rows.getString(2)
                            + " amount=" + rows.getLong(3) + " balance_after=" + rows.getLong(4)
                            + " reason=" + escape(rows.getString(5)) + " created_at=" + rows.getLong(6));
                }
            } finally {
                rows.close();
            }
        } finally {
            ledgerStatement.close();
        }
        appendBounded(lines, "bank_ledger", ledger, MAX_PAYLOAD_LEDGER_ROWS);
    }

    private static void appendBounded(List<String> lines, String label, List<String> rows, int maximum) {
        int limit = Math.min(rows.size(), maximum);
        for (int index = 0; index < limit; index++) {
            lines.add(rows.get(index));
        }
        if (rows.size() > maximum) {
            lines.add(label + " rows omitted=" + (rows.size() - maximum));
        }
    }

    /** Deletes related rows child-first so the delete also works without enforced foreign keys. */
    private void deleteRelated(Connection connection, long guildId) throws SQLException {
        for (String table : DELETED_TABLES) {
            update(connection, "DELETE FROM " + table + " WHERE guild_id=?", Long.valueOf(guildId));
        }
        int removed = update(connection, "DELETE FROM guilds WHERE guild_id=?", Long.valueOf(guildId));
        if (removed != 1) {
            throw new SQLException("Guild delete affected an unexpected number of rows: " + removed);
        }
    }

    /** Refuses to commit when any related row survived the delete. */
    private void verifyDeleted(Connection connection, long guildId) throws SQLException {
        if (count(connection, "SELECT COUNT(*) FROM guilds WHERE guild_id=?", guildId) != 0) {
            throw new PersistenceException("公会 " + guildId + " 删除后仍然存在，已取消本次删除。");
        }
        for (String table : DELETED_TABLES) {
            long remaining = count(connection, "SELECT COUNT(*) FROM " + table + " WHERE guild_id=?", guildId);
            if (remaining != 0L) {
                throw new PersistenceException("公会 " + guildId + " 在 " + table + " 中残留 " + remaining
                        + " 行，已取消本次删除。");
            }
        }
    }

    private void insertSnapshot(Connection connection, GuildDeletionSnapshot snapshot) throws SQLException {
        int affected = update(connection,
                "INSERT INTO " + AdminSchema.TABLE_DELETIONS + " (snapshot_key,deleted_at,guild_id,guild_name,"
                        + "actor_uuid,actor_name,reason,member_count,bank_balance,pending_rewards,audit_key,"
                        + "payload,payload_sha256) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                snapshot.getSnapshotKey(), Long.valueOf(snapshot.getDeletedAt()), Long.valueOf(snapshot.getGuildId()),
                snapshot.getGuildName(), snapshot.getActorId() == null ? null : snapshot.getActorId().toString(),
                snapshot.getActorName(), snapshot.getReason(), Integer.valueOf(snapshot.getMemberCount()),
                Long.valueOf(snapshot.getBankBalance()), Integer.valueOf(snapshot.getPendingRewards()),
                snapshot.getAuditKey(), snapshot.getPayload(), snapshot.getPayloadSha256());
        if (affected != 1) {
            throw new SQLException("Deletion snapshot insert affected an unexpected number of rows");
        }
    }

    // ------------------------------------------------------------------ listing

    @Override
    public List<AdminAuditEntry> recentAudit(int limit) {
        requireListLimit(limit);
        requireSchema();
        List<AdminAuditEntry> entries = new ArrayList<AdminAuditEntry>();
        try (Connection connection = dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT audit_key,created_at,actor_uuid,"
                     + "actor_name,action,guild_id,guild_name,target_uuid,target_name,field_key,old_value,"
                     + "new_value,reason,result,detail FROM " + AdminSchema.TABLE_AUDIT
                     + " ORDER BY created_at DESC,audit_key DESC LIMIT ?")) {
            statement.setInt(1, limit);
            ResultSet rows = statement.executeQuery();
            try {
                while (rows.next()) {
                    AdminAction action = parseAction(rows.getString(5));
                    if (action == null) {
                        continue;
                    }
                    entries.add(AdminAuditEntry.stored(rows.getString(1), rows.getLong(2), parseUuid(rows.getString(3)),
                            rows.getString(4), action, rows.getLong(6), rows.getString(7), parseUuid(rows.getString(8)),
                            rows.getString(9), rows.getString(10), rows.getString(11), rows.getString(12),
                            rows.getString(13), parseResult(rows.getString(14)), rows.getString(15)));
                }
            } finally {
                rows.close();
            }
            return entries;
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read the administrative audit log", exception);
        }
    }

    @Override
    public List<GuildDeletionSnapshot> recentDeletions(int limit) {
        requireListLimit(limit);
        requireSchema();
        List<GuildDeletionSnapshot> snapshots = new ArrayList<GuildDeletionSnapshot>();
        try (Connection connection = dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT snapshot_key,deleted_at,guild_id,"
                     + "guild_name,actor_uuid,actor_name,reason,member_count,bank_balance,pending_rewards,"
                     + "audit_key,payload,payload_sha256 FROM " + AdminSchema.TABLE_DELETIONS
                     + " ORDER BY deleted_at DESC,snapshot_key DESC LIMIT ?")) {
            statement.setInt(1, limit);
            ResultSet rows = statement.executeQuery();
            try {
                while (rows.next()) {
                    snapshots.add(new GuildDeletionSnapshot(rows.getString(1), rows.getLong(2), rows.getLong(3),
                            rows.getString(4), parseUuid(rows.getString(5)), rows.getString(6), rows.getString(7),
                            rows.getInt(8), rows.getLong(9), rows.getInt(10), rows.getString(11), rows.getString(12),
                            rows.getString(13)));
                }
            } finally {
                rows.close();
            }
            return snapshots;
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read the guild deletion snapshots", exception);
        }
    }

    // ------------------------------------------------------------------ transaction core

    private interface GuildMutation {
        void apply(Connection connection, LockedGuild row) throws SQLException;
    }

    /**
     * Locks the guild row, verifies the administrator's {@code updated_at}, applies the change and
     * writes the audit row in one transaction, then reloads the committed aggregate.
     */
    private Guild applyAndReload(final long guildId, final long expectedUpdatedAt, final AdminAuditEntry audit,
                                 final GuildMutation mutation) {
        requireSchema();
        requireAudit(audit, guildId);
        JdbcSupport.inTransaction(dataSource(), new JdbcSupport.Transaction<Void>() {
            @Override public Void run(Connection connection, DatabaseDialect dialect) throws SQLException {
                LockedGuild row = lockGuild(connection, dialect, guildId);
                if (row.updatedAt != expectedUpdatedAt) {
                    throw AdminPreconditionException.stale(guildId);
                }
                mutation.apply(connection, row);
                insertAudit(connection, audit);
                return null;
            }
        });
        Optional<Guild> stored = guildRepository().findById(new GuildId(guildId));
        if (!stored.isPresent()) {
            throw AdminPreconditionException.missing(guildId);
        }
        return stored.get();
    }

    private LockedGuild lockGuild(Connection connection, DatabaseDialect dialect, long guildId) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("SELECT guild_id,guild_name,guild_owner,level,"
                + "experience,tag,tag_color,motd,public_guild,updated_at FROM guilds WHERE guild_id=?"
                + dialect.selectForUpdateSuffix());
        try {
            statement.setLong(1, guildId);
            ResultSet rows = statement.executeQuery();
            try {
                if (!rows.next()) {
                    throw AdminPreconditionException.missing(guildId);
                }
                return new LockedGuild(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getInt(4),
                        rows.getLong(5), rows.getString(6), rows.getString(7), rows.getString(8),
                        rows.getBoolean(9), rows.getLong(10));
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
    }

    private void transferTo(Connection connection, long guildId, String currentOwner, UUID newOwnerId,
                            long nextUpdatedAt) throws SQLException {
        String newOwner = newOwnerId.toString();
        if (currentOwner.equals(newOwner)) {
            throw new IllegalArgumentException("该玩家已经是会长。");
        }
        requireMember(connection, guildId, newOwnerId);
        update(connection, "UPDATE guild_members SET role=? WHERE guild_id=? AND player_uuid=?",
                GuildRole.DEPUTY.name(), Long.valueOf(guildId), currentOwner);
        update(connection, "UPDATE guild_members SET role=? WHERE guild_id=? AND player_uuid=?",
                GuildRole.OWNER.name(), Long.valueOf(guildId), newOwner);
        update(connection, "UPDATE guilds SET guild_owner=?,updated_at=? WHERE guild_id=?",
                newOwner, Long.valueOf(nextUpdatedAt), Long.valueOf(guildId));
    }

    private static void touchGuild(Connection connection, long guildId, long nextUpdatedAt) throws SQLException {
        update(connection, "UPDATE guilds SET updated_at=? WHERE guild_id=?",
                Long.valueOf(nextUpdatedAt), Long.valueOf(guildId));
    }

    private static void requireMember(Connection connection, long guildId, UUID playerId) throws SQLException {
        if (count(connection, "SELECT COUNT(*) FROM guild_members WHERE guild_id=? AND player_uuid=?",
                guildId, playerId.toString()) == 0L) {
            throw new IllegalArgumentException("该玩家不在此公会。");
        }
    }

    private static long nameOwner(Connection connection, String normalizedName) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(
                "SELECT guild_id FROM guilds WHERE guild_name_normalized=?");
        try {
            statement.setString(1, normalizedName);
            ResultSet rows = statement.executeQuery();
            try {
                return rows.next() ? rows.getLong(1) : -1L;
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
    }

    private static long bankBalance(Connection connection, long guildId) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("SELECT balance FROM guild_banks WHERE guild_id=?");
        try {
            statement.setLong(1, guildId);
            ResultSet rows = statement.executeQuery();
            try {
                return rows.next() ? Math.max(0L, rows.getLong(1)) : 0L;
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
    }

    private static void insertAudit(Connection connection, AdminAuditEntry entry) throws SQLException {
        int affected = update(connection,
                "INSERT INTO " + AdminSchema.TABLE_AUDIT + " (audit_key,created_at,actor_uuid,actor_name,action,"
                        + "guild_id,guild_name,target_uuid,target_name,field_key,old_value,new_value,reason,result,"
                        + "detail) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                entry.getAuditKey(), Long.valueOf(entry.getCreatedAt()),
                entry.getActorId() == null ? null : entry.getActorId().toString(), entry.getActorName(),
                entry.getAction().name(), Long.valueOf(entry.getGuildId()), entry.getGuildName(),
                entry.getTargetId() == null ? null : entry.getTargetId().toString(), entry.getTargetName(),
                entry.getFieldKey(), entry.getOldValue(), entry.getNewValue(), entry.getReason(),
                entry.getResult().name(), entry.getDetail());
        if (affected != 1) {
            throw new SQLException("Audit insert affected an unexpected number of rows");
        }
    }

    // ------------------------------------------------------------------ helpers

    private static int update(Connection connection, String sql, Object... arguments) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            bind(statement, arguments);
            return statement.executeUpdate();
        } finally {
            statement.close();
        }
    }

    private static long count(Connection connection, String sql, Object... arguments) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            bind(statement, arguments);
            ResultSet rows = statement.executeQuery();
            try {
                return rows.next() ? rows.getLong(1) : 0L;
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
    }

    private static void bind(PreparedStatement statement, Object... arguments) throws SQLException {
        for (int index = 0; index < arguments.length; index++) {
            Object value = arguments[index];
            int position = index + 1;
            if (value == null) {
                statement.setString(position, null);
            } else if (value instanceof Long) {
                statement.setLong(position, ((Long) value).longValue());
            } else if (value instanceof Integer) {
                statement.setInt(position, ((Integer) value).intValue());
            } else if (value instanceof Boolean) {
                statement.setBoolean(position, ((Boolean) value).booleanValue());
            } else {
                statement.setString(position, String.valueOf(value));
            }
        }
    }

    /** Advances the revision stamp so a same-millisecond replay cannot pass the precondition. */
    private static long nextUpdatedAt(long expectedUpdatedAt) {
        long now = System.currentTimeMillis();
        if (expectedUpdatedAt < now) {
            return now;
        }
        if (expectedUpdatedAt == Long.MAX_VALUE) {
            throw new IllegalArgumentException("公会数据版本已无法继续递增，请刷新后重试。");
        }
        return expectedUpdatedAt + 1L;
    }

    private static void requireAudit(AdminAuditEntry audit, long guildId) {
        if (audit == null) {
            throw new NullPointerException("audit");
        }
        if (audit.getGuildId() != guildId) {
            throw new IllegalArgumentException("审计记录的公会 ID 与操作目标不一致。");
        }
    }

    private static void requireLevel(int level) {
        if (level < Guild.MIN_LEVEL || level > MAX_ADMIN_LEVEL) {
            throw new IllegalArgumentException("等级必须在 " + Guild.MIN_LEVEL + " 到 " + MAX_ADMIN_LEVEL + " 之间。");
        }
    }

    private static void requireExperience(long experience) {
        if (experience < 0L) {
            throw new IllegalArgumentException("经验不能为负数。");
        }
    }

    private static void requirePlayer(UUID playerId) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
    }

    private static void requireListLimit(int limit) {
        if (limit < 1 || limit > MAX_LIST_LIMIT) {
            throw new IllegalArgumentException("limit must be 1.." + MAX_LIST_LIMIT);
        }
    }

    /** Joins the payload lines, truncating deterministically when the bound is exceeded. */
    static String boundPayload(List<String> lines) {
        long totalChars = 0L;
        for (String line : lines) {
            totalChars += line.length() + 1L;
        }
        boolean truncated = totalChars > MAX_PAYLOAD_CHARS;
        StringBuilder builder = new StringBuilder();
        for (String line : lines) {
            String bounded = bound(line, MAX_PAYLOAD_LINE_CHARS);
            if (builder.length() + bounded.length() + 1 > MAX_PAYLOAD_CHARS - TRUNCATION_RESERVE) {
                truncated = true;
                break;
            }
            builder.append(bounded).append('\n');
        }
        if (truncated) {
            builder.append("payload truncated: lines=").append(lines.size()).append(", chars=").append(totalChars);
        }
        if (builder.length() > MAX_PAYLOAD_CHARS) {
            builder.setLength(MAX_PAYLOAD_CHARS);
        }
        return builder.toString();
    }

    /** Recomputes the stored checksum so an archived snapshot can be verified later. */
    public static boolean payloadMatches(GuildDeletionSnapshot snapshot) {
        if (snapshot == null) {
            throw new NullPointerException("snapshot");
        }
        return sha256Hex(snapshot.getPayload()).equals(snapshot.getPayloadSha256());
    }

    public static String sha256Hex(String payload) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(payload.getBytes(UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) {
                int unsigned = value & 0xFF;
                if (unsigned < 0x10) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(unsigned));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new PersistenceException("SHA-256 is unavailable", exception);
        }
    }

    private static String bound(String value, int maximum) {
        if (value == null) {
            return "";
        }
        return value.length() <= maximum ? value : value.substring(0, maximum);
    }

    /** Keeps one payload line on one line so the archive stays a line-oriented format. */
    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\r', ' ').replace('\n', ' ');
    }

    private static String normalize(String name) {
        try {
            return new GuildName(name).getNormalized();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static AdminAction parseAction(String stored) {
        try {
            return AdminAction.valueOf(stored);
        } catch (IllegalArgumentException | NullPointerException ignored) {
            return null;
        }
    }

    private static AuditResult parseResult(String stored) {
        try {
            return AuditResult.valueOf(stored);
        } catch (IllegalArgumentException | NullPointerException ignored) {
            return AuditResult.FAILED;
        }
    }

    private static UUID parseUuid(String stored) {
        if (stored == null || stored.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(stored);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /** Immutable copy of the locked guild row used by the mutations. */
    private static final class LockedGuild {
        private final long guildId;
        private final String guildName;
        private final String ownerId;
        private final int level;
        private final long experience;
        private final String tag;
        private final String tagColor;
        private final String motd;
        private final boolean publicGuild;
        private final long updatedAt;

        private LockedGuild(long guildId, String guildName, String ownerId, int level, long experience, String tag,
                            String tagColor, String motd, boolean publicGuild, long updatedAt) {
            this.guildId = guildId;
            this.guildName = guildName;
            this.ownerId = ownerId;
            this.level = level;
            this.experience = experience;
            this.tag = tag == null ? "" : tag;
            this.tagColor = tagColor == null ? "" : tagColor;
            this.motd = motd == null ? "" : motd;
            this.publicGuild = publicGuild;
            this.updatedAt = updatedAt;
        }
    }
}

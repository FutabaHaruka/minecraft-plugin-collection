package com.guild.persistence;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Persistence boundary for the guild-online activity ledger.
 *
 * <p>Two responsibilities are deliberately kept apart:</p>
 * <ul>
 *   <li>{@link #settle(ActivitySettlementRequest)} runs entirely inside one JDBC transaction: it verifies
 *       guild membership, the stored checkpoint, the daily tier limit and the idempotency key, then applies
 *       guild experience plus member contribution and records every external reward item.</li>
 *   <li>The reward-item state machine ({@link #claimRewardItem}, {@link #completeRewardItem}) records an
 *       external action before it runs, so an ambiguous outcome can be parked as
 *       {@link ActivityRewardState#UNCERTAIN} instead of being replayed.</li>
 * </ul>
 *
 * <p>Generated identifiers are read back through the natural unique key rather than
 * {@code getGeneratedKeys()}, which returns the whole inserted row on PostgreSQL.</p>
 */
public final class GuildActivityRepository {
    private static final int MAX_LIST_LIMIT = 1000;
    private static final int MAX_DETAIL_LENGTH = 512;
    private static final int MAX_RECORD_ID_LENGTH = 96;

    private final DataSource dataSource;
    private final GuildRepository guildRepository;

    public GuildActivityRepository(DataSource dataSource) {
        if (dataSource == null) {
            throw new NullPointerException("dataSource");
        }
        this.dataSource = dataSource;
        this.guildRepository = new GuildRepository(dataSource);
    }

    /**
     * Stable ledger record id of one reward item. Derived from the idempotency key so it can be rebuilt
     * without a database round trip and stays valid across an export and import.
     */
    public static String recordId(UUID playerId, LocalDate activityDate, int tierIndex, String rewardId) {
        if (playerId == null) { throw new NullPointerException("playerId"); }
        if (activityDate == null) { throw new NullPointerException("activityDate"); }
        if (rewardId == null) { throw new NullPointerException("rewardId"); }
        return playerId + "|" + activityDate + "|" + tierIndex + "|" + rewardId;
    }

    // ------------------------------------------------------------------ progress

    public Optional<ActivityProgress> findProgress(UUID playerId, LocalDate activityDate) {
        requirePlayer(playerId);
        requireDate(activityDate);
        try (Connection connection = dataSource.getConnection()) {
            return Optional.ofNullable(readProgress(connection, null, playerId, activityDate, false));
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read guild activity progress", exception);
        }
    }

    /**
     * Writes a periodic checkpoint. A checkpoint older than the stored row is ignored, so a late write from
     * a previous guild or a previous day boundary cannot roll the ledger back.
     */
    public ActivityProgress saveProgress(final ActivityProgress progress) {
        if (progress == null) {
            throw new NullPointerException("progress");
        }
        return JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<ActivityProgress>() {
            @Override public ActivityProgress run(Connection connection, DatabaseDialect dialect) throws SQLException {
                writeProgress(connection, dialect, progress);
                ActivityProgress stored = readProgress(connection, dialect, progress.getPlayerId(),
                        progress.getActivityDate(), false);
                if (stored == null) {
                    throw new PersistenceException("Activity progress disappeared after it was written");
                }
                return stored;
            }
        });
    }

    /**
     * Writes several checkpoints in one transaction. The shutdown tail is written from the primary thread
     * while the plugin is being disabled, so a partially applied batch would lose the remaining players.
     */
    public void saveProgressBatch(final List<ActivityProgress> progress) {
        if (progress == null) {
            throw new NullPointerException("progress");
        }
        if (progress.isEmpty()) {
            return;
        }
        JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Void>() {
            @Override public Void run(Connection connection, DatabaseDialect dialect) throws SQLException {
                for (ActivityProgress row : progress) {
                    if (row == null) {
                        throw new NullPointerException("progress contains null");
                    }
                    writeProgress(connection, dialect, row);
                }
                return null;
            }
        });
    }

    /** Drops the whole day row for one player; returns whether a row was removed. */
    public boolean deleteProgress(final UUID playerId, final LocalDate activityDate) {
        requirePlayer(playerId);
        requireDate(activityDate);
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("DELETE FROM " + ActivitySchema.TABLE_PROGRESS
                     + " WHERE player_uuid=? AND activity_date=?")) {
            statement.setString(1, playerId.toString());
            statement.setString(2, activityDate.toString());
            return statement.executeUpdate() == 1;
        } catch (SQLException exception) {
            throw new PersistenceException("Could not delete guild activity progress", exception);
        }
    }

    // ------------------------------------------------------------------ settlement

    /**
     * Settles one tier atomically. Guild experience and the member contribution are incremented with
     * {@code +=} so a stale cache snapshot can never overwrite a concurrent change.
     */
    public ActivitySettlementResult settle(final ActivitySettlementRequest request) {
        if (request == null) {
            throw new NullPointerException("request");
        }
        ActivitySettlementResult result;
        try {
            result = JdbcSupport.inTransaction(dataSource, (connection, dialect) ->
                    applySettlement(connection, dialect, request));
        } catch (PersistenceException.CommitUncertainException failure) {
            ActivitySettlementResult confirmed;
            try {
                confirmed = findCommittedSettlement(request);
            } catch (RuntimeException | SQLException checkFailure) {
                failure.addSuppressed(checkFailure);
                throw failure;
            }
            result = confirmed != null ? confirmed : JdbcSupport.inTransaction(dataSource, (connection, dialect) ->
                    applySettlement(connection, dialect, request));
        }
        if (!result.isApplied()) {
            return result;
        }
        Guild guild = guildRepository.findById(new GuildId(request.getGuildId())).orElse(null);
        return result.withGuild(guild);
    }

    private ActivitySettlementResult findCommittedSettlement(ActivitySettlementRequest request) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT settlement_id,guild_id,guild_experience FROM "
                     + ActivitySchema.TABLE_SETTLEMENTS + " WHERE player_uuid=? AND activity_date=? AND tier_index=?")) {
            statement.setString(1, request.getPlayerId().toString());
            statement.setString(2, request.getActivityDateText());
            statement.setInt(3, request.getTierIndex());
            long settlementId;
            long guildId;
            long creditedExperience;
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next()) {
                    return null;
                }
                settlementId = row.getLong(1);
                guildId = row.getLong(2);
                creditedExperience = row.getLong(3);
            }
            ActivityProgress progress = readProgress(connection, null, request.getPlayerId(), request.getActivityDate(), false);
            int tier = request.getTierIndex();
            int settledTiers = progress == null ? tier : Math.max(tier, progress.getSettledTiers());
            if (guildId != request.getGuildId()) {
                return ActivitySettlementResult.notApplied(ActivitySettlementResult.Status.ALREADY_SETTLED,
                        tier, settledTiers, request.getGuildId());
            }
            return ActivitySettlementResult.applied(tier, settledTiers, guildId, creditedExperience, settlementId,
                    readRewardItems(connection, settlementId), null);
        }
    }

    private ActivitySettlementResult applySettlement(Connection connection, DatabaseDialect dialect,
                                                     ActivitySettlementRequest request) throws SQLException {
        long now = System.currentTimeMillis();
        ActivityProgress progress = readProgress(connection, dialect, request.getPlayerId(),
                request.getActivityDate(), true);
        int settledTiers = progress == null ? 0 : progress.getSettledTiers();
        int tier = request.getTierIndex();
        if (tier <= settledTiers || settlementExists(connection, request)) {
            return ActivitySettlementResult.notApplied(ActivitySettlementResult.Status.ALREADY_SETTLED,
                    tier, Math.max(tier, settledTiers), request.getGuildId());
        }
        if (tier > request.getDailyTierLimit()) {
            return ActivitySettlementResult.notApplied(ActivitySettlementResult.Status.CAP_REACHED,
                    tier, settledTiers, request.getGuildId());
        }
        if (memberGuildId(connection, request.getPlayerId()) != request.getGuildId()) {
            return ActivitySettlementResult.notApplied(ActivitySettlementResult.Status.GUILD_MISMATCH,
                    tier, settledTiers, request.getGuildId());
        }
        long intervalMillis = request.getIntervalMillis();
        long unsettledMillis = request.getAccumulatedMillis();
        if (tier != settledTiers + 1 || intervalMillis <= 0L || unsettledMillis < intervalMillis) {
            return ActivitySettlementResult.notApplied(ActivitySettlementResult.Status.NOT_READY,
                    tier, settledTiers, request.getGuildId());
        }

        long appliedExperience = 0L;
        if (request.getGuildExperience() > 0L) {
            applyGuildExperience(connection, dialect, request, now);
            appliedExperience = request.getGuildExperience();
        }
        long settlementId = insertSettlement(connection, request, appliedExperience, now);
        List<ActivityRewardItem> items = insertRewardItems(connection, settlementId, request, now);
        ActivityProgress updated = new ActivityProgress(request.getPlayerId(), request.getActivityDate(),
                request.getGuildId(), unsettledMillis - intervalMillis, tier,
                progress == null ? now : Math.max(now, progress.getUpdatedAt()));
        if (progress == null) {
            insertProgress(connection, updated);
        } else {
            updateProgress(connection, updated);
        }
        return ActivitySettlementResult.applied(tier, tier, request.getGuildId(), appliedExperience,
                settlementId, items, null);
    }

    private void applyGuildExperience(Connection connection, DatabaseDialect dialect, ActivitySettlementRequest request,
                                      long now) throws SQLException {
        long amount = request.getGuildExperience();
        PreparedStatement read = connection.prepareStatement("SELECT experience,daily_experience FROM guilds"
                + " WHERE guild_id=?" + ActivitySql.lockSuffix(dialect));
        long experience;
        long dailyExperience;
        try {
            read.setLong(1, request.getGuildId());
            ResultSet rows = read.executeQuery();
            try {
                if (!rows.next()) {
                    throw new PersistenceException("Guild disappeared before activity settlement: "
                            + request.getGuildId());
                }
                experience = rows.getLong(1);
                dailyExperience = rows.getLong(2);
            } finally {
                rows.close();
            }
        } finally {
            read.close();
        }
        try {
            Math.addExact(experience, amount);
            Math.addExact(dailyExperience, amount);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Guild experience would overflow", exception);
        }
        PreparedStatement guild = connection.prepareStatement("UPDATE guilds SET experience=experience+?,"
                + "daily_experience=daily_experience+?,updated_at=? WHERE guild_id=?");
        try {
            guild.setLong(1, amount);
            guild.setLong(2, amount);
            guild.setLong(3, now);
            guild.setLong(4, request.getGuildId());
            if (guild.executeUpdate() != 1) {
                throw new PersistenceException("Guild experience update affected an unexpected number of rows");
            }
        } finally {
            guild.close();
        }
        PreparedStatement member = connection.prepareStatement("UPDATE guild_members SET"
                + " total_contribution=total_contribution+?,daily_contribution=daily_contribution+?"
                + " WHERE guild_id=? AND player_uuid=?");
        try {
            member.setLong(1, amount);
            member.setLong(2, amount);
            member.setLong(3, request.getGuildId());
            member.setString(4, request.getPlayerId().toString());
            if (member.executeUpdate() != 1) {
                throw new PersistenceException("Guild membership changed during activity settlement");
            }
        } finally {
            member.close();
        }
    }

    private long insertSettlement(Connection connection, ActivitySettlementRequest request, long guildExperience,
                                  long now) throws SQLException {
        PreparedStatement insert = connection.prepareStatement("INSERT INTO " + ActivitySchema.TABLE_SETTLEMENTS
                + " (player_uuid,activity_date,tier_index,guild_id,guild_experience,created_at) VALUES (?,?,?,?,?,?)");
        try {
            insert.setString(1, request.getPlayerId().toString());
            insert.setString(2, request.getActivityDate().toString());
            insert.setInt(3, request.getTierIndex());
            insert.setLong(4, request.getGuildId());
            insert.setLong(5, guildExperience);
            insert.setLong(6, now);
            if (insert.executeUpdate() != 1) {
                throw new SQLException("Activity settlement insert affected an unexpected number of rows");
            }
        } finally {
            insert.close();
        }
        PreparedStatement read = connection.prepareStatement("SELECT settlement_id FROM "
                + ActivitySchema.TABLE_SETTLEMENTS + " WHERE player_uuid=? AND activity_date=? AND tier_index=?");
        try {
            read.setString(1, request.getPlayerId().toString());
            read.setString(2, request.getActivityDate().toString());
            read.setInt(3, request.getTierIndex());
            ResultSet rows = read.executeQuery();
            try {
                if (!rows.next()) {
                    throw new PersistenceException("Activity settlement could not be read back after insert");
                }
                return rows.getLong(1);
            } finally {
                rows.close();
            }
        } finally {
            read.close();
        }
    }

    private List<ActivityRewardItem> insertRewardItems(Connection connection, long settlementId,
                                                       ActivitySettlementRequest request, long now) throws SQLException {
        List<ActivityRewardSpec> specs = request.getRewardSpecs();
        if (specs.isEmpty()) {
            return new ArrayList<ActivityRewardItem>();
        }
        PreparedStatement insert = connection.prepareStatement("INSERT INTO " + ActivitySchema.TABLE_REWARD_ITEMS
                + " (settlement_id,item_index,reward_type,player_uuid,guild_id,activity_date,tier_index,amount,"
                + "reward_id,record_id,state,attempts,detail,created_at,updated_at,policy_signature)"
                + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
        try {
            for (int index = 0; index < specs.size(); index++) {
                ActivityRewardSpec spec = specs.get(index);
                insert.setLong(1, settlementId);
                insert.setInt(2, index);
                insert.setString(3, spec.getType().name());
                insert.setString(4, request.getPlayerId().toString());
                insert.setLong(5, request.getGuildId());
                insert.setString(6, request.getActivityDate().toString());
                insert.setInt(7, request.getTierIndex());
                if (spec.getAmount() == null) {
                    insert.setNull(8, java.sql.Types.BIGINT);
                } else {
                    insert.setLong(8, spec.getAmount().longValue());
                }
                insert.setString(9, spec.getRewardId());
                insert.setString(10, recordId(request.getPlayerId(), request.getActivityDate(),
                        request.getTierIndex(), spec.getRewardId()));
                insert.setString(11, ActivityRewardState.PENDING.name());
                insert.setInt(12, 0);
                insert.setString(13, null);
                insert.setLong(14, now);
                insert.setLong(15, now);
                insert.setString(16, spec.getPolicySignature());
                if (insert.executeUpdate() != 1) {
                    throw new SQLException("Activity reward item insert affected an unexpected number of rows");
                }
            }
        } finally {
            insert.close();
        }
        return readRewardItems(connection, settlementId);
    }


    private boolean settlementExists(Connection connection, ActivitySettlementRequest request) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("SELECT settlement_id FROM "
                + ActivitySchema.TABLE_SETTLEMENTS + " WHERE player_uuid=? AND activity_date=? AND tier_index=?");
        try {
            statement.setString(1, request.getPlayerId().toString());
            statement.setString(2, request.getActivityDate().toString());
            statement.setInt(3, request.getTierIndex());
            ResultSet rows = statement.executeQuery();
            try {
                return rows.next();
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
    }

    private long memberGuildId(Connection connection, UUID playerId) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("SELECT guild_id FROM guild_members"
                + " WHERE player_uuid=?");
        try {
            statement.setString(1, playerId.toString());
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

    // ------------------------------------------------------------------ reward item state machine

    /**
     * Claims a pending item for execution. The compare-and-set is the only way into
     * {@link ActivityRewardState#IN_PROGRESS}, so two dispatchers cannot execute one item twice.
     */
    public boolean claimRewardItem(final String recordId) {
        requireRecordId(recordId);
        return JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Boolean>() {
            @Override public Boolean run(Connection connection, DatabaseDialect dialect) throws SQLException {
                PreparedStatement statement = connection.prepareStatement("UPDATE "
                        + ActivitySchema.TABLE_REWARD_ITEMS + " SET state=?,attempts=attempts+1,updated_at=?"
                        + " WHERE record_id=? AND state=?");
                try {
                    statement.setString(1, ActivityRewardState.IN_PROGRESS.name());
                    statement.setLong(2, System.currentTimeMillis());
                    statement.setString(3, recordId);
                    statement.setString(4, ActivityRewardState.PENDING.name());
                    return Boolean.valueOf(statement.executeUpdate() == 1);
                } finally {
                    statement.close();
                }
            }
        }).booleanValue();
    }

    /**
     * Parks a PENDING row that no longer matches the configured policy as
     * {@link ActivityRewardState#UNCERTAIN}, keyed by its original record id, its original policy
     * fingerprint and the PENDING state. The fingerprint is left untouched. Returns {@code true}
     * only when this call moved the row out of PENDING; a concurrent claim or a second pass
     * changes nothing.
     */
    public boolean parkPendingRewardItem(final String recordId, final String expectedPolicySignature,
                                         final String detail) {
        requireRecordId(recordId);
        if (expectedPolicySignature == null || expectedPolicySignature.isEmpty()) {
            throw new NullPointerException("expectedPolicySignature");
        }
        final String storedDetail = truncate(detail == null ? "reward policy changed; manual reconciliation required"
                : detail);
        return JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Boolean>() {
            @Override public Boolean run(Connection connection, DatabaseDialect dialect) throws SQLException {
                PreparedStatement statement = connection.prepareStatement("UPDATE "
                        + ActivitySchema.TABLE_REWARD_ITEMS + " SET state=?,detail=?,updated_at=?"
                        + " WHERE record_id=? AND state=? AND policy_signature=?");
                try {
                    statement.setString(1, ActivityRewardState.UNCERTAIN.name());
                    statement.setString(2, storedDetail);
                    statement.setLong(3, System.currentTimeMillis());
                    statement.setString(4, recordId);
                    statement.setString(5, ActivityRewardState.PENDING.name());
                    statement.setString(6, expectedPolicySignature);
                    return Boolean.valueOf(statement.executeUpdate() == 1);
                } finally {
                    statement.close();
                }
            }
        }).booleanValue();
    }

    /** Releases a claim when the dispatcher confirms it did not call the external action. */
    public boolean releaseRewardItem(String recordId, String detail) {
        return finishClaim(recordId, ActivityRewardState.PENDING, detail);
    }

    /** Records the outcome of a previously claimed item. */
    public boolean completeRewardItem(String recordId, ActivityRewardState outcome, String detail) {
        if (outcome == null) {
            throw new NullPointerException("outcome");
        }
        if (outcome != ActivityRewardState.SUCCEEDED && outcome != ActivityRewardState.FAILED
                && outcome != ActivityRewardState.UNCERTAIN) {
            throw new IllegalArgumentException("outcome must be SUCCEEDED, FAILED or UNCERTAIN");
        }
        return finishClaim(recordId, outcome, detail);
    }

    private boolean finishClaim(final String recordId, final ActivityRewardState outcome, String detail) {
        requireRecordId(recordId);
        final String storedDetail = truncate(detail);
        return JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Boolean>() {
            @Override public Boolean run(Connection connection, DatabaseDialect dialect) throws SQLException {
                PreparedStatement statement = connection.prepareStatement("UPDATE "
                        + ActivitySchema.TABLE_REWARD_ITEMS + " SET state=?,detail=?,updated_at=?"
                        + " WHERE record_id=? AND state=?");
                try {
                    statement.setString(1, outcome.name());
                    statement.setString(2, storedDetail);
                    statement.setLong(3, System.currentTimeMillis());
                    statement.setString(4, recordId);
                    statement.setString(5, ActivityRewardState.IN_PROGRESS.name());
                    return Boolean.valueOf(statement.executeUpdate() == 1);
                } finally {
                    statement.close();
                }
            }
        }).booleanValue();
    }

    /**
     * Parks every item that was mid-flight when the process stopped as
     * {@link ActivityRewardState#UNCERTAIN}. Must run before the first dispatch after startup so an
     * ambiguous external action is never replayed automatically.
     */
    public int markInFlightItemsUncertain(final String detail) {
        final String storedDetail = truncate(detail == null ? "interrupted before the outcome was recorded" : detail);
        return JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Integer>() {
            @Override public Integer run(Connection connection, DatabaseDialect dialect) throws SQLException {
                PreparedStatement statement = connection.prepareStatement("UPDATE "
                        + ActivitySchema.TABLE_REWARD_ITEMS + " SET state=?,detail=?,updated_at=? WHERE state=?");
                try {
                    statement.setString(1, ActivityRewardState.UNCERTAIN.name());
                    statement.setString(2, storedDetail);
                    statement.setLong(3, System.currentTimeMillis());
                    statement.setString(4, ActivityRewardState.IN_PROGRESS.name());
                    return Integer.valueOf(statement.executeUpdate());
                } finally {
                    statement.close();
                }
            }
        }).intValue();
    }

    // ------------------------------------------------------------------ queries

    public List<ActivityRewardItem> listRewardItems(UUID playerId, LocalDate activityDate) {
        requirePlayer(playerId);
        requireDate(activityDate);
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(rewardItemSelect()
                     + " WHERE player_uuid=? AND activity_date=? ORDER BY tier_index,item_index")) {
            statement.setString(1, playerId.toString());
            statement.setString(2, activityDate.toString());
            return readRewardItems(statement);
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read guild activity reward items", exception);
        }
    }

    public Map<Integer, Long> listCreditedExperience(UUID playerId, LocalDate day) {
        requirePlayer(playerId);
        requireDate(day);
        Map<Integer, Long> result = new LinkedHashMap<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT tier_index,guild_experience FROM "
                     + ActivitySchema.TABLE_SETTLEMENTS
                     + " WHERE player_uuid=? AND activity_date=? AND guild_experience>0 ORDER BY tier_index")) {
            statement.setString(1, playerId.toString());
            statement.setString(2, day.toString());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.put(rows.getInt(1), rows.getLong(2));
                }
            }
            return result;
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read credited guild activity experience", exception);
        }
    }

    public List<ActivityRewardItem> listPendingItems(UUID playerId, LocalDate throughDay, int limit) {
        requirePlayer(playerId);
        requireDate(throughDay);
        requireListLimit(limit);
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(rewardItemSelect()
                     + " WHERE player_uuid=? AND activity_date<=? AND state=? ORDER BY item_id LIMIT ?")) {
            statement.setString(1, playerId.toString());
            statement.setString(2, throughDay.toString());
            statement.setString(3, ActivityRewardState.PENDING.name());
            statement.setInt(4, limit);
            return readRewardItems(statement);
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read pending guild activity items", exception);
        }
    }

    public List<ActivityRewardItem> listRewardItemsByGuild(long guildId, int limit) {
        if (guildId <= 0L) {
            throw new IllegalArgumentException("guildId must be positive");
        }
        requireListLimit(limit);
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(rewardItemSelect()
                     + " WHERE guild_id=? ORDER BY item_id DESC LIMIT ?")) {
            statement.setLong(1, guildId);
            statement.setInt(2, limit);
            return readRewardItems(statement);
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read guild activity reward items", exception);
        }
    }

    public List<ActivityRewardItem> listRewardItemsByState(ActivityRewardState state, int limit) {
        if (state == null) {
            throw new NullPointerException("state");
        }
        requireListLimit(limit);
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(rewardItemSelect()
                     + " WHERE state=? ORDER BY item_id DESC LIMIT ?")) {
            statement.setString(1, state.name());
            statement.setInt(2, limit);
            return readRewardItems(statement);
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read guild activity reward items", exception);
        }
    }

    /**
     * Exact count and one page of reward items in the given states, ordered by
     * {@code updated_at DESC, item_id DESC}. The offset is clamped to the counted total, so a far
     * page costs at most one scan of the matching rows, and the page is read with a single
     * {@code LIMIT ? OFFSET ?} supported by SQLite, MySQL, MariaDB and PostgreSQL alike.
     */
    public Page<ActivityRewardItem> listRewardItemsByStates(List<ActivityRewardState> states, long offset, int limit) {
        if (states == null) {
            throw new NullPointerException("states");
        }
        List<ActivityRewardState> unique = new ArrayList<ActivityRewardState>();
        for (ActivityRewardState state : states) {
            if (state == null) {
                throw new NullPointerException("states contains null");
            }
            if (!unique.contains(state)) {
                unique.add(state);
            }
        }
        requireListLimit(limit);
        if (unique.isEmpty()) {
            return Page.empty();
        }
        final String in = placeholders(unique.size());
        try (Connection connection = dataSource.getConnection()) {
            long total = countRewardItemsByStates(connection, in, unique);
            long from = Math.min(Math.max(0L, offset), total);
            List<ActivityRewardItem> items = new ArrayList<ActivityRewardItem>(limit);
            if (from < total) {
                PreparedStatement statement = connection.prepareStatement(rewardItemSelect()
                        + " WHERE state IN (" + in + ") ORDER BY updated_at DESC,item_id DESC LIMIT ? OFFSET ?");
                try {
                    bindStates(statement, 1, unique);
                    statement.setInt(unique.size() + 1, limit);
                    statement.setLong(unique.size() + 2, from);
                    items = readRewardItems(statement);
                } finally {
                    statement.close();
                }
            }
            return new Page<ActivityRewardItem>(items, total, from);
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read guild activity reward items", exception);
        }
    }

    private long countRewardItemsByStates(Connection connection, String in, List<ActivityRewardState> states)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM "
                + ActivitySchema.TABLE_REWARD_ITEMS + " WHERE state IN (" + in + ")")) {
            bindStates(statement, 1, states);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0L;
            }
        }
    }

    private static void bindStates(PreparedStatement statement, int start, List<ActivityRewardState> states)
            throws SQLException {
        int index = start;
        for (ActivityRewardState state : states) {
            statement.setString(index++, state.name());
        }
    }

    private static String placeholders(int count) {
        StringBuilder text = new StringBuilder(count * 2);
        for (int index = 0; index < count; index++) {
            if (index > 0) {
                text.append(',');
            }
            text.append('?');
        }
        return text.toString();
    }

    /** One bounded page together with the exact total and the effective offset it was read at. */
    public static final class Page<T> {
        private final List<T> items;
        private final long total;
        private final long offset;

        public Page(List<T> items, long total, long offset) {
            this.items = items == null ? new ArrayList<T>() : items;
            this.total = Math.max(0L, total);
            this.offset = Math.max(0L, offset);
        }

        public static <T> Page<T> empty() {
            return new Page<T>(new ArrayList<T>(), 0L, 0L);
        }

        public List<T> getItems() {
            return items;
        }

        public long getTotal() {
            return total;
        }

        public long getOffset() {
            return offset;
        }
    }

    /** Every stored day row for one date, used by the admin reconciliation page and by snapshots. */
    public List<ActivityProgress> listProgressByDate(LocalDate activityDate, int limit) {
        requireDate(activityDate);
        requireListLimit(limit);
        List<ActivityProgress> result = new ArrayList<ActivityProgress>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT player_uuid,guild_id,"
                     + "accumulated_millis,settled_tiers,updated_at FROM " + ActivitySchema.TABLE_PROGRESS
                     + " WHERE activity_date=? ORDER BY player_uuid LIMIT ?")) {
            statement.setString(1, activityDate.toString());
            statement.setInt(2, limit);
            ResultSet rows = statement.executeQuery();
            try {
                while (rows.next()) {
                    result.add(new ActivityProgress(UUID.fromString(rows.getString(1)), activityDate,
                            rows.getLong(2), rows.getLong(3), rows.getInt(4), rows.getLong(5)));
                }
            } finally {
                rows.close();
            }
            return result;
        } catch (SQLException exception) {
            throw new PersistenceException("Could not read guild activity progress", exception);
        }
    }

    // ------------------------------------------------------------------ internals

    private void writeProgress(Connection connection, DatabaseDialect dialect, ActivityProgress progress)
            throws SQLException {
        ActivityProgress current = readProgress(connection, dialect, progress.getPlayerId(),
                progress.getActivityDate(), true);
        if (current != null && (progress.getUpdatedAt() < current.getUpdatedAt()
                || progress.getSettledTiers() < current.getSettledTiers())) {
            return;
        }
        if (current == null) {
            insertProgress(connection, progress);
        } else {
            updateProgress(connection, progress);
        }
    }

    private ActivityProgress readProgress(Connection connection, DatabaseDialect dialect, UUID playerId,
                                          LocalDate activityDate, boolean lock) throws SQLException {
        String sql = "SELECT guild_id,accumulated_millis,settled_tiers,updated_at FROM "
                + ActivitySchema.TABLE_PROGRESS + " WHERE player_uuid=? AND activity_date=?"
                + (lock && dialect != null ? ActivitySql.lockSuffix(dialect) : "");
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            statement.setString(1, playerId.toString());
            statement.setString(2, activityDate.toString());
            ResultSet rows = statement.executeQuery();
            try {
                if (!rows.next()) {
                    return null;
                }
                return new ActivityProgress(playerId, activityDate, rows.getLong(1), rows.getLong(2),
                        rows.getInt(3), rows.getLong(4));
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
    }

    private void insertProgress(Connection connection, ActivityProgress progress) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("INSERT INTO " + ActivitySchema.TABLE_PROGRESS
                + " (player_uuid,activity_date,guild_id,accumulated_millis,settled_tiers,updated_at)"
                + " VALUES (?,?,?,?,?,?)");
        try {
            statement.setString(1, progress.getPlayerId().toString());
            statement.setString(2, progress.getActivityDate().toString());
            statement.setLong(3, progress.getGuildId());
            statement.setLong(4, progress.getAccumulatedMillis());
            statement.setInt(5, progress.getSettledTiers());
            statement.setLong(6, progress.getUpdatedAt());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Activity progress insert affected an unexpected number of rows");
            }
        } finally {
            statement.close();
        }
    }

    private void updateProgress(Connection connection, ActivityProgress progress) throws SQLException {
        PreparedStatement statement = connection.prepareStatement("UPDATE " + ActivitySchema.TABLE_PROGRESS
                + " SET guild_id=?,accumulated_millis=?,settled_tiers=?,updated_at=?"
                + " WHERE player_uuid=? AND activity_date=?");
        try {
            statement.setLong(1, progress.getGuildId());
            statement.setLong(2, progress.getAccumulatedMillis());
            statement.setInt(3, progress.getSettledTiers());
            statement.setLong(4, progress.getUpdatedAt());
            statement.setString(5, progress.getPlayerId().toString());
            statement.setString(6, progress.getActivityDate().toString());
            if (statement.executeUpdate() != 1) {
                throw new PersistenceException("Activity progress changed during checkpoint save");
            }
        } finally {
            statement.close();
        }
    }

    private List<ActivityRewardItem> readRewardItems(Connection connection, long settlementId) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(rewardItemSelect()
                + " WHERE settlement_id=? ORDER BY item_index");
        try {
            statement.setLong(1, settlementId);
            return readRewardItems(statement);
        } finally {
            statement.close();
        }
    }

    private List<ActivityRewardItem> readRewardItems(PreparedStatement statement) throws SQLException {
        List<ActivityRewardItem> items = new ArrayList<ActivityRewardItem>();
        ResultSet rows = statement.executeQuery();
        try {
            while (rows.next()) {
                items.add(readRewardItem(rows));
            }
        } finally {
            rows.close();
        }
        return items;
    }

    private ActivityRewardItem readRewardItem(ResultSet rows) throws SQLException {
        long amountValue = rows.getLong(9);
        Long amount = rows.wasNull() ? null : Long.valueOf(amountValue);
        ActivityRewardType type;
        ActivityRewardState state = ActivityRewardState.fromStored(rows.getString(12));
        try {
            type = ActivityRewardType.fromStored(rows.getString(4));
        } catch (IllegalArgumentException exception) {
            type = ActivityRewardType.COMMAND;
            state = ActivityRewardState.UNCERTAIN;
        }
        return new ActivityRewardItem(rows.getLong(1), rows.getLong(2), rows.getInt(3), type,
                UUID.fromString(rows.getString(5)), rows.getLong(6), parseActivityDate(rows.getString(7)),
                rows.getInt(8), amount, rows.getString(10), rows.getString(17), rows.getString(11),
                state, rows.getInt(13), rows.getString(14), rows.getLong(15), rows.getLong(16));
    }

    private static String rewardItemSelect() {
        return "SELECT item_id,settlement_id,item_index,reward_type,player_uuid,guild_id,activity_date,tier_index,"
                + "amount,reward_id,record_id,state,attempts,detail,created_at,updated_at,policy_signature FROM "
                + ActivitySchema.TABLE_REWARD_ITEMS;
    }

    private static String truncate(String detail) {
        if (detail == null) {
            return null;
        }
        return detail.length() <= MAX_DETAIL_LENGTH ? detail : detail.substring(0, MAX_DETAIL_LENGTH);
    }

    private static void requirePlayer(UUID playerId) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
    }

    private static void requireDate(LocalDate activityDate) {
        if (activityDate == null) {
            throw new NullPointerException("activityDate");
        }
    }

    private static void requireRecordId(String recordId) {
        if (recordId == null) {
            throw new NullPointerException("recordId");
        }
        if (recordId.length() > MAX_RECORD_ID_LENGTH) {
            throw new IllegalArgumentException("recordId must be at most " + MAX_RECORD_ID_LENGTH + " characters");
        }
    }

    private static void requireListLimit(int limit) {
        if (limit < 1 || limit > MAX_LIST_LIMIT) {
            throw new IllegalArgumentException("limit must be 1.." + MAX_LIST_LIMIT);
        }
    }

    /** Rejects a non-ISO date so a corrupt value can never be written and later break a day boundary. */
    static LocalDate parseActivityDate(String value) {
        if (value == null) {
            throw new NullPointerException("activityDate");
        }
        LocalDate parsed;
        try {
            parsed = LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("activityDate must be an ISO date (yyyy-MM-dd): " + value, exception);
        }
        if (!parsed.toString().equals(value)) {
            throw new IllegalArgumentException("activityDate must be canonical ISO yyyy-MM-dd: " + value);
        }
        return parsed;
    }
}

package com.guild.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * Cancels the guild-online reward items that a guild delete would strand.
 *
 * <p>This is the activity module's side of the delete transaction described by
 * {@link AdminGuildDeleteContributor}: every method receives the live delete connection, so the
 * cancellations commit together with the audit row, the deletion snapshot and the guild delete.</p>
 *
 * <p>Scope of a cancellation is deliberately narrow:</p>
 * <ul>
 *   <li>Only {@link ActivityRewardState#PENDING} rows are cancelled. They were persisted but never
 *       claimed, so no external action can have happened for them.</li>
 *   <li>{@link ActivityRewardState#IN_PROGRESS} and {@link ActivityRewardState#UNCERTAIN} rows are
 *       left untouched: their outcome is unknown and hiding that would destroy the reconciliation
 *       evidence an operator needs.</li>
 *   <li>Terminal rows and the settled tier history stay untouched, so the audit trail and the
 *       per-player daily cap remain meaningful after the guild is gone.</li>
 * </ul>
 *
 * <p>A cancelled row becomes {@link ActivityRewardState#FAILED} with a recognizable detail prefix,
 * which is the state that already means "confirmed not to have happened". Nothing is replayed and
 * no external action is executed here.</p>
 *
 * <p>It uses the table names published by {@link ActivitySchema} instead of adding methods to
 * {@link GuildActivityRepository}, so the ledger implementation stays owned by the activity
 * module. A database without the activity tables reports zero work instead of failing the delete.</p>
 */
public final class ActivityAdminDeleteContributor implements AdminGuildDeleteContributor {
    /** Detail prefix that marks a reward item cancelled because its guild was deleted. */
    public static final String CANCEL_MARKER = "guild_delete_cancel:";

    /** Maximum number of reward rows described in one deletion snapshot. */
    public static final int MAX_DESCRIBED_ITEMS = 100;

    private static final int MAX_DETAIL_CHARS = 160;
    private static final String CANCEL_DETAIL = CANCEL_MARKER + "公会已删除，待发奖励已取消";
    private static final ActivityAdminDeleteContributor INSTANCE = new ActivityAdminDeleteContributor();

    private ActivityAdminDeleteContributor() { }

    /** Shared stateless instance, ready to hand to a delete transaction. */
    public static ActivityAdminDeleteContributor create() {
        return INSTANCE;
    }

    @Override
    public int countPendingRewards(Connection connection, long guildId) throws SQLException {
        if (!hasRewardTable(connection)) {
            return 0;
        }
        return (int) count(connection, "SELECT COUNT(*) FROM " + ActivitySchema.TABLE_REWARD_ITEMS
                + " WHERE guild_id=? AND state=?", guildId, ActivityRewardState.PENDING.name());
    }

    @Override
    public int cancelPendingRewards(Connection connection, long guildId) throws SQLException {
        if (!hasRewardTable(connection)) {
            return 0;
        }
        PreparedStatement statement = connection.prepareStatement("UPDATE " + ActivitySchema.TABLE_REWARD_ITEMS
                + " SET state=?,detail=?,updated_at=? WHERE guild_id=? AND state=?");
        try {
            statement.setString(1, ActivityRewardState.FAILED.name());
            statement.setString(2, CANCEL_DETAIL);
            statement.setLong(3, System.currentTimeMillis());
            statement.setLong(4, guildId);
            statement.setString(5, ActivityRewardState.PENDING.name());
            return statement.executeUpdate();
        } finally {
            statement.close();
        }
    }

    @Override
    public void describe(Connection connection, long guildId, List<String> payloadLines) throws SQLException {
        if (!hasRewardTable(connection)) {
            payloadLines.add("activity_rewards unavailable");
            return;
        }
        payloadLines.add("activity_rewards guild_id=" + guildId
                + " cancelled=" + countCancelled(connection, guildId)
                + " pending=" + countByState(connection, guildId, ActivityRewardState.PENDING)
                + " in_progress=" + countByState(connection, guildId, ActivityRewardState.IN_PROGRESS)
                + " uncertain=" + countByState(connection, guildId, ActivityRewardState.UNCERTAIN)
                + " failed=" + countByState(connection, guildId, ActivityRewardState.FAILED)
                + " succeeded=" + countByState(connection, guildId, ActivityRewardState.SUCCEEDED));
        payloadLines.add("activity_rewards_kept retained=1 reason=history_and_reconciliation_state");
        describeItems(connection, guildId, payloadLines);
    }

    private void describeItems(Connection connection, long guildId, List<String> payloadLines) throws SQLException {
        int stored = 0;
        PreparedStatement statement = connection.prepareStatement("SELECT item_id,state,reward_type,player_uuid,"
                + "activity_date,tier_index,amount,attempts,detail FROM " + ActivitySchema.TABLE_REWARD_ITEMS
                + " WHERE guild_id=? ORDER BY item_id DESC LIMIT ?");
        try {
            statement.setLong(1, guildId);
            statement.setInt(2, MAX_DESCRIBED_ITEMS + 1);
            ResultSet rows = statement.executeQuery();
            try {
                while (rows.next()) {
                    stored++;
                    if (stored > MAX_DESCRIBED_ITEMS) {
                        continue;
                    }
                    payloadLines.add("activity_reward_item item_id=" + rows.getLong(1) + " state=" + rows.getString(2)
                            + " type=" + rows.getString(3) + " player_uuid=" + rows.getString(4)
                            + " activity_date=" + rows.getString(5) + " tier=" + rows.getInt(6)
                            + " amount=" + rows.getLong(7) + " attempts=" + rows.getInt(8)
                            + " detail=" + bound(rows.getString(9)));
                }
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
        if (stored > MAX_DESCRIBED_ITEMS) {
            payloadLines.add("activity_reward_item rows omitted=" + (stored - MAX_DESCRIBED_ITEMS));
        }
    }

    private static long countByState(Connection connection, long guildId, ActivityRewardState state)
            throws SQLException {
        return count(connection, "SELECT COUNT(*) FROM " + ActivitySchema.TABLE_REWARD_ITEMS
                + " WHERE guild_id=? AND state=?", guildId, state.name());
    }

    private static long countCancelled(Connection connection, long guildId) throws SQLException {
        return count(connection, "SELECT COUNT(*) FROM " + ActivitySchema.TABLE_REWARD_ITEMS
                + " WHERE guild_id=? AND state=? AND detail LIKE ?", guildId,
                ActivityRewardState.FAILED.name(), CANCEL_MARKER + "%");
    }

    private static boolean hasRewardTable(Connection connection) throws SQLException {
        return JdbcSupport.tableExists(connection, ActivitySchema.TABLE_REWARD_ITEMS);
    }

    private static long count(Connection connection, String sql, Object... arguments) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            for (int index = 0; index < arguments.length; index++) {
                Object value = arguments[index];
                if (value instanceof Long) {
                    statement.setLong(index + 1, ((Long) value).longValue());
                } else {
                    statement.setString(index + 1, String.valueOf(value));
                }
            }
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

    private static String bound(String value) {
        if (value == null) {
            return "";
        }
        String single = value.replace('\r', ' ').replace('\n', ' ');
        return single.length() <= MAX_DETAIL_CHARS ? single : single.substring(0, MAX_DETAIL_CHARS);
    }
}

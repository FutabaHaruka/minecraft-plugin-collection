package com.guild.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * Optional participant in the guild delete transaction.
 *
 * <p>The activity ledger owns tables that the admin module must not hard-code, so the ledger
 * supplies this hook. It runs inside the same transaction as the audit row, the deletion
 * snapshot and the guild delete: either everything commits or nothing does.</p>
 */
public interface AdminGuildDeleteContributor {
    /** Counts rewards that are still pending and would be lost with this guild. */
    int countPendingRewards(Connection connection, long guildId) throws SQLException;

    /** Cancels rewards that have not been executed yet; returns how many rows were cancelled. */
    int cancelPendingRewards(Connection connection, long guildId) throws SQLException;

    /** Appends auditable lines to the deletion snapshot payload. */
    void describe(Connection connection, long guildId, List<String> payloadLines) throws SQLException;
}

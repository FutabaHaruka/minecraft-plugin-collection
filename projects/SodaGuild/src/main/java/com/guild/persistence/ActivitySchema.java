package com.guild.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Additive schema for the guild-online activity ledger.
 *
 * <p>These tables deliberately carry no foreign key to {@code guilds}: settled daily quota, applied
 * settlements and pending reward items must survive guild disband or deletion so the audit trail and the
 * per-player daily cap stay meaningful. Import order between the three tables is therefore unconstrained.</p>
 *
 * <p>{@link #create(Connection, DatabaseDialect)} is idempotent and safe against a fresh database, an
 * imported v3 SQLite database and an existing v4 database.</p>
 */
public final class ActivitySchema {
    /** Stable identifier used by migration diagnostics. */
    public static final String NAME = "activity";

    public static final String TABLE_PROGRESS = "guild_activity_progress";
    public static final String TABLE_SETTLEMENTS = "guild_activity_settlements";
    public static final String TABLE_REWARD_ITEMS = "guild_activity_reward_items";

    /** Tables a snapshot must cover, in a stable order. */
    public static final String[] TABLES = { TABLE_PROGRESS, TABLE_SETTLEMENTS, TABLE_REWARD_ITEMS };

    private ActivitySchema() { }

    public static void create(Connection connection, DatabaseDialect dialect) throws SQLException {
        Statement statement = connection.createStatement();
        try {
            statement.execute("CREATE TABLE IF NOT EXISTS " + TABLE_PROGRESS + " ("
                    + "player_uuid VARCHAR(36) NOT NULL,activity_date VARCHAR(10) NOT NULL,"
                    + "guild_id BIGINT NOT NULL,accumulated_millis BIGINT NOT NULL DEFAULT 0,"
                    + "settled_tiers INTEGER NOT NULL DEFAULT 0,updated_at BIGINT NOT NULL,"
                    + "PRIMARY KEY (player_uuid,activity_date))");
            statement.execute("CREATE TABLE IF NOT EXISTS " + TABLE_SETTLEMENTS + " (settlement_id "
                    + dialect.autoIncrementIdColumn() + ",player_uuid VARCHAR(36) NOT NULL,"
                    + "activity_date VARCHAR(10) NOT NULL,tier_index INTEGER NOT NULL,guild_id BIGINT NOT NULL,"
                    + "guild_experience BIGINT NOT NULL DEFAULT 0,created_at BIGINT NOT NULL,"
                    + "UNIQUE (player_uuid,activity_date,tier_index))");
            statement.execute("CREATE TABLE IF NOT EXISTS " + TABLE_REWARD_ITEMS + " (item_id "
                    + dialect.autoIncrementIdColumn() + ",settlement_id BIGINT NOT NULL,item_index INTEGER NOT NULL,"
                    + "reward_type VARCHAR(32) NOT NULL,player_uuid VARCHAR(36) NOT NULL,guild_id BIGINT NOT NULL,"
                    + "activity_date VARCHAR(10) NOT NULL,tier_index INTEGER NOT NULL,amount BIGINT,"
                    + "reward_id VARCHAR(32) NOT NULL,policy_signature VARCHAR(64) NOT NULL,"
                    + "record_id VARCHAR(96) NOT NULL,state VARCHAR(16) NOT NULL,"
                    + "attempts INTEGER NOT NULL DEFAULT 0,detail VARCHAR(512),created_at BIGINT NOT NULL,"
                    + "updated_at BIGINT NOT NULL,"
                    + "UNIQUE (record_id),UNIQUE (player_uuid,activity_date,tier_index,reward_id))");
        } finally {
            statement.close();
        }
    }

    /** Tables from {@link #TABLES} that are still missing; empty when the activity schema is complete. */
    public static List<String> missingTables(Connection connection) throws SQLException {
        List<String> missing = new ArrayList<String>();
        for (String table : TABLES) {
            if (!JdbcSupport.tableExists(connection, table)) {
                missing.add(table);
            }
        }
        return missing;
    }

    public static boolean isPresent(Connection connection) throws SQLException {
        return missingTables(connection).isEmpty();
    }
}

package com.guild.persistence;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

/** SQL differences deliberately kept small and explicit. */
public enum DatabaseDialect {
    SQLITE,
    MYSQL;

    public static DatabaseDialect detect(Connection connection) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        String product = metadata.getDatabaseProductName().toLowerCase(java.util.Locale.ROOT);
        if (product.contains("sqlite")) {
            return SQLITE;
        }
        if (product.contains("mysql") || product.contains("mariadb")) {
            return MYSQL;
        }
        throw new SQLException("Unsupported database product: " + metadata.getDatabaseProductName());
    }

    public String autoIncrementIdColumn() {
        return this == SQLITE ? "INTEGER PRIMARY KEY AUTOINCREMENT" : "BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY";
    }

    public String booleanType() {
        return this == SQLITE ? "INTEGER" : "TINYINT(1)";
    }

    public String upsertBankSql() {
        if (this == SQLITE) {
            return "INSERT INTO guild_banks (guild_id,balance,updated_at) VALUES (?,?,?) "
                    + "ON CONFLICT(guild_id) DO UPDATE SET balance=excluded.balance,updated_at=excluded.updated_at";
        }
        return "INSERT INTO guild_banks (guild_id,balance,updated_at) VALUES (?,?,?) "
                + "ON DUPLICATE KEY UPDATE balance=VALUES(balance),updated_at=VALUES(updated_at)";
    }

    public String upsertPlayerSettingsSql() {
        if (this == SQLITE) {
            return "INSERT INTO player_settings (player_uuid,guild_invites,join_notifications,updated_at) VALUES (?,?,?,?) "
                    + "ON CONFLICT(player_uuid) DO UPDATE SET guild_invites=excluded.guild_invites,"
                    + "join_notifications=excluded.join_notifications,updated_at=excluded.updated_at";
        }
        return "INSERT INTO player_settings (player_uuid,guild_invites,join_notifications,updated_at) VALUES (?,?,?,?) "
                + "ON DUPLICATE KEY UPDATE guild_invites=VALUES(guild_invites),"
                + "join_notifications=VALUES(join_notifications),updated_at=VALUES(updated_at)";
    }
}

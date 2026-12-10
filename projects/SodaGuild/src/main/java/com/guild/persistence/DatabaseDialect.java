package com.guild.persistence;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Locale;

/** SQL differences deliberately kept small and explicit. */
public enum DatabaseDialect {
    SQLITE("SQLite"),
    MYSQL("MySQL"),
    MARIADB("MariaDB"),
    POSTGRESQL("PostgreSQL");

    private final String displayName;

    DatabaseDialect(String displayName) {
        this.displayName = displayName;
    }

    public static DatabaseDialect detect(Connection connection) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        String product = metadata.getDatabaseProductName().toLowerCase(Locale.ROOT);
        if (product.contains("sqlite")) {
            return SQLITE;
        }
        // MariaDB reports itself through the MariaDB driver only; MySQL Connector/J against a
        // MariaDB server still reports "MySQL", and both accept the same SQL below.
        if (product.contains("mariadb")) {
            return MARIADB;
        }
        if (product.contains("mysql")) {
            return MYSQL;
        }
        if (product.contains("postgres")) {
            return POSTGRESQL;
        }
        throw new SQLException("Unsupported database product: " + metadata.getDatabaseProductName()
                + ". SodaGuild supports SQLite, MySQL, MariaDB and PostgreSQL.");
    }

    public String displayName() {
        return displayName;
    }

    /** True for MySQL and MariaDB, which share the {@code ON DUPLICATE KEY} and row-lock behaviour. */
    public boolean isMySqlFamily() {
        return this == MYSQL || this == MARIADB;
    }

    public String autoIncrementIdColumn() {
        switch (this) {
            case SQLITE:
                return "INTEGER PRIMARY KEY AUTOINCREMENT";
            case POSTGRESQL:
                return "BIGSERIAL PRIMARY KEY";
            default:
                return "BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY";
        }
    }

    public String booleanType() {
        switch (this) {
            case SQLITE:
                return "INTEGER";
            case POSTGRESQL:
                return "BOOLEAN";
            default:
                return "TINYINT(1)";
        }
    }

    /** Column default for a boolean column; PostgreSQL rejects {@code DEFAULT 0}/{@code DEFAULT 1}. */
    public String booleanLiteral(boolean value) {
        if (this == POSTGRESQL) {
            return value ? "TRUE" : "FALSE";
        }
        return value ? "1" : "0";
    }

    /** Table options appended to a {@code CREATE TABLE} statement. */
    public String createTableSuffix() {
        return isMySqlFamily() ? " ENGINE=InnoDB" : "";
    }

    /** Row-lock clause for a read that must be followed by a write in the same transaction. */
    public String selectForUpdateSuffix() {
        return this == SQLITE ? "" : " FOR UPDATE";
    }

    /**
     * MySQL, MariaDB and PostgreSQL lock nothing when {@code SELECT ... FOR UPDATE} matches no row,
     * so the first write to a child table is serialized by locking the parent guild row instead.
     * SQLite serializes writers with its database-level write lock.
     */
    public boolean locksParentRowBeforeBalanceUpsert() {
        return this != SQLITE;
    }

    public String upsertBankSql() {
        if (this == SQLITE || this == POSTGRESQL) {
            return "INSERT INTO guild_banks (guild_id,balance,updated_at) VALUES (?,?,?) "
                    + "ON CONFLICT(guild_id) DO UPDATE SET balance=excluded.balance,updated_at=excluded.updated_at";
        }
        return "INSERT INTO guild_banks (guild_id,balance,updated_at) VALUES (?,?,?) "
                + "ON DUPLICATE KEY UPDATE balance=VALUES(balance),updated_at=VALUES(updated_at)";
    }

    public String upsertPlayerSettingsSql() {
        if (this == SQLITE || this == POSTGRESQL) {
            return "INSERT INTO player_settings (player_uuid,guild_invites,join_notifications,updated_at) VALUES (?,?,?,?) "
                    + "ON CONFLICT(player_uuid) DO UPDATE SET guild_invites=excluded.guild_invites,"
                    + "join_notifications=excluded.join_notifications,updated_at=excluded.updated_at";
        }
        return "INSERT INTO player_settings (player_uuid,guild_invites,join_notifications,updated_at) VALUES (?,?,?,?) "
                + "ON DUPLICATE KEY UPDATE guild_invites=VALUES(guild_invites),"
                + "join_notifications=VALUES(join_notifications),updated_at=VALUES(updated_at)";
    }

    /** MySQL-family upserts report 2 for an update and 0 for an unchanged row, so exact counts are SQLite-only. */
    public boolean expectsSingleRowUpsertCount() {
        return this == SQLITE;
    }
}

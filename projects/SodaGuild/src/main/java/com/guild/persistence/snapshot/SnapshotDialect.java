package com.guild.persistence.snapshot;

import java.util.Locale;

/**
 * The database families the snapshot layer adapts to.
 *
 * <p>This is intentionally separate from {@code com.guild.persistence.DatabaseDialect}:
 * that enum drives the plugin's own DDL and upsert statements, while this one only selects
 * snapshot-specific behaviour such as how an identity sequence is realigned after explicit
 * identifiers were loaded. Recognising a product here never enables it as a storage backend.
 */
public enum SnapshotDialect {
    SQLITE,
    MYSQL,
    MARIADB,
    POSTGRESQL,
    UNKNOWN;

    public static SnapshotDialect fromProductName(String productName) {
        String product = productName == null ? "" : productName.toLowerCase(Locale.ROOT);
        if (product.contains("sqlite")) {
            return SQLITE;
        }
        if (product.contains("mariadb")) {
            return MARIADB;
        }
        if (product.contains("mysql")) {
            return MYSQL;
        }
        if (product.contains("postgres")) {
            return POSTGRESQL;
        }
        return UNKNOWN;
    }

    /** Short label used in admin-facing reports. */
    public String label() {
        switch (this) {
            case SQLITE: return "SQLite";
            case MYSQL: return "MySQL";
            case MARIADB: return "MariaDB";
            case POSTGRESQL: return "PostgreSQL";
            default: return "未知数据库";
        }
    }

    public boolean supportsIdentityRealignment() {
        return this == MYSQL || this == MARIADB || this == POSTGRESQL || this == SQLITE;
    }
}

package com.guild.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Dialect-specific SQL for the activity ledger.
 *
 * <p>Dialects are recognised by {@link DatabaseDialect#name()} rather than by enum identity so this file
 * keeps compiling while the dialect set is extended, and an unrecognised dialect fails with a clear
 * message instead of silently emitting MySQL syntax.</p>
 */
final class ActivitySql {
    private ActivitySql() { }

    enum Family { SQLITE, MYSQL, POSTGRES }

    static Family familyOf(DatabaseDialect dialect) {
        if (dialect == null) {
            throw new NullPointerException("dialect");
        }
        String name = dialect.name();
        if (name.contains("SQLITE")) { return Family.SQLITE; }
        if (name.contains("MYSQL") || name.contains("MARIADB")) { return Family.MYSQL; }
        if (name.contains("POSTGRES")) { return Family.POSTGRES; }
        throw new IllegalArgumentException("Unsupported database dialect for activity storage: " + name);
    }

    static String idColumn(DatabaseDialect dialect) {
        Family family = familyOf(dialect);
        if (family == Family.SQLITE) { return "INTEGER PRIMARY KEY AUTOINCREMENT"; }
        if (family == Family.POSTGRES) { return "BIGSERIAL PRIMARY KEY"; }
        return "BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY";
    }

    /**
     * SQLite has no row locks: its single-writer transaction already serialises writers, and the caller
     * enforces the single database writer thread anyway.
     */
    static String lockSuffix(DatabaseDialect dialect) {
        return familyOf(dialect) == Family.SQLITE ? "" : " FOR UPDATE";
    }
}

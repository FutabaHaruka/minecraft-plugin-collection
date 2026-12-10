package com.guild.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Additive schema for administrative writes.
 *
 * <p>Both tables deliberately carry no foreign key to {@code guilds}. An audit row and the
 * deletion snapshot must outlive the guild they describe, otherwise a delete would erase its own
 * evidence. That also keeps the import order of a data snapshot unconstrained.</p>
 *
 * <p>{@link #create(Connection, DatabaseDialect)} is idempotent and therefore safe on a fresh
 * database, an imported v3 SQLite database and an existing v4 database. No index is created:
 * {@code CREATE INDEX IF NOT EXISTS} is not portable to MySQL/MariaDB, and the audit tables are
 * only read by bounded administrator queries ordered by time.</p>
 */
public final class AdminSchema implements SchemaExtension {
    /** Stable identifier used in diagnostics and schema history. */
    public static final String NAME = "admin";

    public static final String TABLE_AUDIT = "guild_admin_audit";
    public static final String TABLE_DELETIONS = "guild_deletion_snapshots";

    /** Tables a data snapshot must cover, in a stable order. */
    public static final String[] TABLES = { TABLE_AUDIT, TABLE_DELETIONS };

    private static final AdminSchema INSTANCE = new AdminSchema();

    private AdminSchema() { }

    /**
     * The extension the plugin registers next to the activity extension, so the admin tables are
     * created by migration instead of by the store's lazy path.
     */
    public static SchemaExtension extension() {
        return INSTANCE;
    }

    /** Static hook for a caller that only wants the DDL, without holding a {@link SchemaExtension}. */
    public static void createSchema(Connection connection, DatabaseDialect dialect) throws SQLException {
        INSTANCE.create(connection, dialect);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<String> tables() {
        return Arrays.asList(TABLE_AUDIT, TABLE_DELETIONS);
    }

    @Override
    public void create(Connection connection, DatabaseDialect dialect) throws SQLException {
        Statement statement = connection.createStatement();
        try {
            statement.execute("CREATE TABLE IF NOT EXISTS " + TABLE_AUDIT + " ("
                    + "audit_key VARCHAR(36) PRIMARY KEY,created_at BIGINT NOT NULL,"
                    + "actor_uuid VARCHAR(36),actor_name VARCHAR(64) NOT NULL,"
                    + "action VARCHAR(32) NOT NULL,guild_id BIGINT NOT NULL,guild_name VARCHAR(128) NOT NULL,"
                    + "target_uuid VARCHAR(36),target_name VARCHAR(64) NOT NULL,"
                    + "field_key VARCHAR(64) NOT NULL,old_value VARCHAR(512) NOT NULL,new_value VARCHAR(512) NOT NULL,"
                    + "reason VARCHAR(512) NOT NULL,result VARCHAR(16) NOT NULL,detail VARCHAR(1024) NOT NULL)"
                    + dialect.createTableSuffix());
            statement.execute("CREATE TABLE IF NOT EXISTS " + TABLE_DELETIONS + " ("
                    + "snapshot_key VARCHAR(36) PRIMARY KEY,deleted_at BIGINT NOT NULL,"
                    + "guild_id BIGINT NOT NULL,guild_name VARCHAR(128) NOT NULL,"
                    + "actor_uuid VARCHAR(36),actor_name VARCHAR(64) NOT NULL,reason VARCHAR(512) NOT NULL,"
                    + "member_count INTEGER NOT NULL,bank_balance BIGINT NOT NULL,pending_rewards INTEGER NOT NULL,"
                    + "audit_key VARCHAR(36) NOT NULL,payload TEXT NOT NULL,payload_sha256 VARCHAR(64) NOT NULL)"
                    + dialect.createTableSuffix());
        } finally {
            statement.close();
        }
    }

    /** Tables from {@link #TABLES} that are still missing; empty when the admin schema is complete. */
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

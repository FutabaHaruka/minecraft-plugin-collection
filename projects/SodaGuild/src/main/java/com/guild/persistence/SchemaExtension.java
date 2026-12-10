package com.guild.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;

/**
 * A module-owned slice of the database schema. Implementations are applied by
 * {@link SchemaV4} and {@link MigrationService} so a new module can add its tables without
 * editing the core v4 layout.
 */
public interface SchemaExtension {
    /** Stable identifier used in diagnostics and schema history. */
    String name();

    /**
     * Creates the module's missing tables and indexes. Must be idempotent
     * ({@code CREATE TABLE IF NOT EXISTS}) because it runs on every startup.
     */
    void create(Connection connection, DatabaseDialect dialect) throws SQLException;

    /**
     * Tables this extension owns. A leftover module table without {@code guilds} is an incomplete
     * schema, so migration refuses to bootstrap an empty guild table over that residue instead of
     * silently discarding it. Optional indexes and future tables may be omitted.
     */
    default List<String> tables() {
        return Collections.emptyList();
    }
}

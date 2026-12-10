package com.guild.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;

/** Owns the identity-safe v4 table layout. Legacy tables are never dropped here. */
public final class SchemaV4 {
    public static final int VERSION = 4;

    private SchemaV4() { }

    public static void create(Connection connection, DatabaseDialect dialect) throws SQLException {
        create(connection, dialect, Collections.<SchemaExtension>emptyList());
    }

    /** Creates the core v4 tables and then every module extension. */
    public static void create(Connection connection, DatabaseDialect dialect,
                              Iterable<SchemaExtension> extensions) throws SQLException {
        Statement statement = connection.createStatement();
        try {
            String bool = dialect.booleanType();
            String suffix = dialect.createTableSuffix();
            statement.execute("CREATE TABLE IF NOT EXISTS guilds ("
                    + "guild_id " + dialect.autoIncrementIdColumn() + ","
                    + "guild_name VARCHAR(128) NOT NULL,guild_name_plain VARCHAR(128) NOT NULL,"
                    + "guild_name_normalized VARCHAR(128) NOT NULL UNIQUE,guild_owner VARCHAR(36) NOT NULL,"
                    + "created_at BIGINT NOT NULL,updated_at BIGINT NOT NULL,level INTEGER NOT NULL DEFAULT 1,"
                    + "experience BIGINT NOT NULL DEFAULT 0,daily_experience BIGINT NOT NULL DEFAULT 0,"
                    + "tag VARCHAR(128) NOT NULL DEFAULT '',tag_color VARCHAR(64) NOT NULL DEFAULT '',"
                    + "motd VARCHAR(1024) NOT NULL DEFAULT '',public_guild " + bool + " NOT NULL DEFAULT "
                    + dialect.booleanLiteral(false) + ")" + suffix);
            statement.execute("CREATE TABLE IF NOT EXISTS guild_members ("
                    + "guild_id BIGINT NOT NULL,player_uuid VARCHAR(36) NOT NULL,role VARCHAR(16) NOT NULL,"
                    + "custom_title VARCHAR(256),custom_title_format VARCHAR(128) NOT NULL DEFAULT '',"
                    + "nickname VARCHAR(128),joined_at BIGINT NOT NULL,total_contribution BIGINT NOT NULL DEFAULT 0,"
                    + "daily_contribution BIGINT NOT NULL DEFAULT 0,muted_until BIGINT NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY (guild_id,player_uuid),UNIQUE (player_uuid),"
                    + "FOREIGN KEY (guild_id) REFERENCES guilds(guild_id) ON DELETE CASCADE)" + suffix);
            statement.execute("CREATE TABLE IF NOT EXISTS guild_permissions ("
                    + "guild_id BIGINT NOT NULL,permission_key VARCHAR(128) NOT NULL,minimum_role VARCHAR(16) NOT NULL,"
                    + "PRIMARY KEY (guild_id,permission_key),FOREIGN KEY (guild_id) REFERENCES guilds(guild_id) ON DELETE CASCADE)"
                    + suffix);
            statement.execute("CREATE TABLE IF NOT EXISTS guild_banks (guild_id BIGINT PRIMARY KEY,balance BIGINT NOT NULL DEFAULT 0,"
                    + "updated_at BIGINT NOT NULL,FOREIGN KEY (guild_id) REFERENCES guilds(guild_id) ON DELETE CASCADE)"
                    + suffix);
            statement.execute("CREATE TABLE IF NOT EXISTS guild_bank_ledger (entry_id " + dialect.autoIncrementIdColumn() + ","
                    + "guild_id BIGINT NOT NULL,actor_uuid VARCHAR(36),amount BIGINT NOT NULL,balance_after BIGINT NOT NULL,"
                    + "reason VARCHAR(512),created_at BIGINT NOT NULL,"
                    + "FOREIGN KEY (guild_id) REFERENCES guilds(guild_id) ON DELETE CASCADE)" + suffix);
            statement.execute("CREATE TABLE IF NOT EXISTS player_settings (player_uuid VARCHAR(36) PRIMARY KEY,"
                    + "guild_invites " + bool + " NOT NULL DEFAULT " + dialect.booleanLiteral(true)
                    + ",join_notifications " + bool + " NOT NULL DEFAULT " + dialect.booleanLiteral(true)
                    + ",updated_at BIGINT NOT NULL)" + suffix);
            statement.execute("CREATE TABLE IF NOT EXISTS guild_schema_history (schema_version INTEGER PRIMARY KEY,"
                    + "applied_at BIGINT NOT NULL,details VARCHAR(1024) NOT NULL)" + suffix);
            statement.execute("CREATE TABLE IF NOT EXISTS guild_migration_map (legacy_guild_name VARCHAR(128) PRIMARY KEY,"
                    + "guild_id BIGINT NOT NULL UNIQUE,FOREIGN KEY (guild_id) REFERENCES guilds(guild_id) ON DELETE CASCADE)"
                    + suffix);
        } finally {
            statement.close();
        }
        ensure(connection, dialect, extensions);
    }

    /**
     * Applies module extensions without touching the caller's transaction state, so it also serves
     * the already-migrated path where an extension table may still be missing.
     */
    public static void ensure(Connection connection, DatabaseDialect dialect,
                              Iterable<SchemaExtension> extensions) throws SQLException {
        if (extensions == null) {
            return;
        }
        for (SchemaExtension extension : extensions) {
            if (extension == null) {
                throw new NullPointerException("extension");
            }
            extension.create(connection, dialect);
        }
    }
}

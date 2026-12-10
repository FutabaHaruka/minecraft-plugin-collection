package com.guild.bukkit.service;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;
import com.guild.persistence.DataSourceFactory;
import com.guild.persistence.MigrationReport;
import com.guild.persistence.MigrationService;
import com.guild.persistence.PersistenceException;
import com.guild.persistence.PlayerSettingsRepository;
import com.guild.persistence.DatabaseDiagnostics;
import com.guild.persistence.IntegrityReport;
import com.guild.persistence.SchemaExtension;
import com.guild.persistence.StorageConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Bukkit persistence boundary backed by the v4 JDBC repository. The adapter owns the
 * datasource lifecycle and never falls back to volatile storage.
 */
public final class JdbcGuildRepositoryAdapter implements GuildRepository {
    private final StorageConfig storage;
    private final boolean autoMigrate;
    private final Path migrationBackupDirectory;
    private final List<SchemaExtension> schemaExtensions;
    private HikariDataSource dataSource;
    private com.guild.persistence.GuildRepository delegate;
    private com.guild.persistence.GuildBankRepository bankRepository;
    private PlayerSettingsRepository playerSettingsRepository;
    private DatabaseDiagnostics diagnostics;
    private MigrationReport migrationReport;
    private volatile boolean closed;

    public JdbcGuildRepositoryAdapter(StorageConfig storage, boolean autoMigrate) {
        this(storage, autoMigrate, null);
    }

    /**
     * @param migrationBackupDirectory target directory for a physical SQLite v3 backup;
     *                                 null retains the migration service's sibling-file default.
     */
    public JdbcGuildRepositoryAdapter(StorageConfig storage, boolean autoMigrate, Path migrationBackupDirectory) {
        this(storage, autoMigrate, migrationBackupDirectory, null);
    }

    /**
     * @param schemaExtensions module tables created alongside the core v4 layout; may be empty.
     */
    public JdbcGuildRepositoryAdapter(StorageConfig storage, boolean autoMigrate, Path migrationBackupDirectory,
                                      Iterable<SchemaExtension> schemaExtensions) {
        if (storage == null) {
            throw new NullPointerException("storage");
        }
        this.storage = storage;
        this.autoMigrate = autoMigrate;
        this.migrationBackupDirectory = migrationBackupDirectory == null ? null
                : migrationBackupDirectory.toAbsolutePath().normalize();
        List<SchemaExtension> extensions = new ArrayList<SchemaExtension>();
        if (schemaExtensions != null) {
            for (SchemaExtension extension : schemaExtensions) {
                if (extension == null) {
                    throw new NullPointerException("extension");
                }
                extensions.add(extension);
            }
        }
        this.schemaExtensions = extensions;
    }

    @Override
    public void open() {
        if (closed) {
            throw new IllegalStateException("JDBC guild repository is closed");
        }
        if (dataSource != null) {
            return;
        }
        HikariDataSource opened = null;
        try {
            opened = DataSourceFactory.create(storage);
            if (autoMigrate) {
                MigrationService migrations = new MigrationService(opened, storage, java.time.Clock.systemUTC(),
                        migrationBackupDirectory, schemaExtensions);
                migrationReport = migrations.migrate();
            } else {
                verifyCurrentSchema(opened);
                migrationReport = null;
            }
            if (closed) {
                opened.close();
                throw new IllegalStateException("JDBC guild repository was closed during startup");
            }
            dataSource = opened;
            delegate = new com.guild.persistence.GuildRepository(opened);
            bankRepository = new com.guild.persistence.GuildBankRepository(opened);
            playerSettingsRepository = new PlayerSettingsRepository(opened);
            diagnostics = new DatabaseDiagnostics(opened);
        } catch (RuntimeException exception) {
            if (opened != null) {
                opened.close();
            }
            throw exception;
        }
    }

    @Override
    public List<Guild> loadAll() {
        requireOpen();
        List<Guild> guilds = new ArrayList<Guild>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT guild_id FROM guilds ORDER BY guild_id");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                GuildId id = new GuildId(rows.getLong(1));
                Guild guild = delegate.findById(id).orElseThrow(() -> new PersistenceException("Guild disappeared while loading: " + id));
                guilds.add(guild);
            }
            return guilds;
        } catch (SQLException exception) {
            throw new PersistenceException("Could not enumerate guilds", exception);
        }
    }

    /** Persists a new aggregate and returns a reloaded instance with the database-assigned ID. */
    @Override
    public Guild create(Guild guild) {
        requireOpen();
        GuildId id = delegate.create(guild);
        return delegate.findById(id).orElseThrow(() -> new PersistenceException("Created guild could not be reloaded: " + id));
    }

    @Override
    public void save(Guild guild) {
        requireOpen();
        delegate.save(guild);
    }

    @Override
    public void rename(GuildId guildId, GuildName name) {
        requireOpen();
        delegate.rename(guildId, name);
    }

    @Override
    public void delete(GuildId guildId) {
        requireOpen();
        delegate.delete(guildId);
    }

    @Override
    public long applyBankChange(GuildId guildId, long amount, java.util.UUID actorId, String reason) {
        requireOpen();
        return bankRepository.apply(guildId, amount, actorId, reason);
    }

    @Override
    public Guild addExperience(GuildId guildId, java.util.Map<java.util.UUID, Long> contributions) {
        requireOpen();
        return delegate.addExperience(guildId, contributions);
    }

    @Override
    public void flush() {
        requireOpen();
        // Each delegate mutation is committed transactionally; Hikari has no pending write buffer.
    }

    @Override
    public void close() {
        closed = true;
        if (dataSource != null) {
            dataSource.close();
        }
        dataSource = null;
        delegate = null;
        bankRepository = null;
        playerSettingsRepository = null;
        diagnostics = null;
    }

    /** Player settings persistence is only exposed after the adapter has opened. */
    public PlayerSettingsRepository getPlayerSettingsRepository() {
        requireOpen();
        return playerSettingsRepository;
    }

    /** Shares the single opened pool with module repositories; never returns a second datasource. */
    public javax.sql.DataSource getDataSource() {
        requireOpen();
        return dataSource;
    }

    /** Runs DatabaseDiagnostics on the caller's database worker thread. */
    public IntegrityReport inspectDatabase() {
        requireOpen();
        return diagnostics.inspect();
    }

    public MigrationReport getMigrationReport() {
        return migrationReport;
    }

    public StorageConfig getStorageConfig() {
        return storage;
    }

    private void verifyCurrentSchema(HikariDataSource source) {
        try (Connection connection = source.getConnection()) {
            String[] requiredTables = { "guilds", "guild_members", "guild_permissions", "guild_banks", "player_settings", "guild_schema_history" };
            for (String table : requiredTables) {
                if (!tableExists(connection, table)) {
                    throw new PersistenceException("Database schema is not v4 (missing table " + table
                            + ") and migration.auto-migrate is false");
                }
            }
            if (!columnExists(connection, "guilds", "guild_id")) {
                throw new PersistenceException("Database schema is not v4 (guilds.guild_id is missing) and migration.auto-migrate is false");
            }
        } catch (SQLException exception) {
            throw new PersistenceException("Could not verify v4 schema while migration.auto-migrate is false", exception);
        }
    }

    private boolean tableExists(Connection connection, String table) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        ResultSet rows = metadata.getTables(null, null, table, new String[] { "TABLE" });
        try {
            if (rows.next()) return true;
        } finally {
            rows.close();
        }
        rows = metadata.getTables(null, null, table.toUpperCase(java.util.Locale.ROOT), new String[] { "TABLE" });
        try {
            return rows.next();
        } finally {
            rows.close();
        }
    }

    private boolean columnExists(Connection connection, String table, String column) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        ResultSet rows = metadata.getColumns(null, null, table, column);
        try {
            if (rows.next()) return true;
        } finally {
            rows.close();
        }
        rows = metadata.getColumns(null, null, table.toUpperCase(java.util.Locale.ROOT), column.toUpperCase(java.util.Locale.ROOT));
        try {
            return rows.next();
        } finally {
            rows.close();
        }
    }

    private void requireOpen() {
        if (closed || dataSource == null || delegate == null) {
            throw new IllegalStateException("JDBC guild repository is not open");
        }
    }
}

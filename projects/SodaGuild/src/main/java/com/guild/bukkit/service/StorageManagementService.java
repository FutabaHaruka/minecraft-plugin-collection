package com.guild.bukkit.service;

import com.guild.persistence.DataSourceFactory;
import com.guild.persistence.DatabaseDialect;
import com.guild.persistence.MigrationService;
import com.guild.persistence.SchemaExtension;
import com.guild.persistence.SchemaV4;
import com.guild.persistence.StorageConfig;
import com.guild.persistence.snapshot.SnapshotCodec;
import com.guild.persistence.snapshot.SnapshotDialect;
import com.guild.persistence.snapshot.SnapshotDocument;
import com.guild.persistence.snapshot.SnapshotException;
import com.guild.persistence.snapshot.SnapshotExportResult;
import com.guild.persistence.snapshot.SnapshotExporter;
import com.guild.persistence.snapshot.SnapshotFiles;
import com.guild.persistence.snapshot.SnapshotImportResult;
import com.guild.persistence.snapshot.SnapshotImporter;
import com.guild.persistence.snapshot.SnapshotPreview;
import com.guild.persistence.snapshot.SnapshotStorageStatus;
import com.guild.persistence.snapshot.SnapshotTable;
import com.guild.persistence.snapshot.SnapshotTables;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin-facing storage management: status, snapshot export, read-only preview and load.
 *
 * <p>Every method here performs blocking JDBC or file I/O and must be invoked on the single
 * database worker thread (through {@code AsyncGuildOperations.storageTask}); nothing in this
 * class touches the Bukkit API, so it can also be exercised directly from a test.
 *
 * <p>Deliberate boundaries:
 * <ul>
 *   <li>Snapshot files live only in {@code <data folder>/snapshots}. Callers pass a bare
 *       file name, never a path, and the name is validated before it is resolved.</li>
 *   <li>This class opens its own short-lived pool per operation and closes it immediately,
 *       so it never borrows the live repository's connections and never depends on how the
 *       JDBC adapter exposes its datasource.</li>
 *   <li>An import never targets the storage the server is currently running on, and never
 *       targets a database that already holds guild rows. Migration to a new backend is
 *       export, configure the new empty target, restart, preview, load, then cut over.</li>
 *   <li>Nothing here reads plugin configuration, credentials or command templates into a
 *       snapshot; only the allowlisted tables travel.</li>
 * </ul>
 */
public final class StorageManagementService {
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private final SnapshotFiles files;
    private final String productVersion;
    private final Clock clock;
    private SnapshotTables tables;
    private List<SchemaExtension> extensions = Collections.emptyList();

    public StorageManagementService(Path dataDirectory, String productVersion) {
        this(dataDirectory, productVersion, Clock.systemUTC());
    }

    public StorageManagementService(Path dataDirectory, String productVersion, Clock clock) {
        if (dataDirectory == null || productVersion == null || clock == null) {
            throw new NullPointerException(dataDirectory == null ? "dataDirectory"
                    : productVersion == null ? "productVersion" : "clock");
        }
        this.files = SnapshotFiles.inside(dataDirectory);
        this.productVersion = productVersion;
        this.clock = clock;
        this.tables = SnapshotTables.standard();
    }

    /** Registers additional allowlisted tables (activity ledger, admin audit, ...). */
    public StorageManagementService withTables(SnapshotTable... additional) {
        this.tables = this.tables.with(additional);
        return this;
    }

    /** Replaces the whole allowlist; used by tests and by modules that own extra tables. */
    public StorageManagementService withTables(SnapshotTables replacement) {
        if (replacement == null) {
            throw new NullPointerException("replacement");
        }
        this.tables = replacement;
        return this;
    }

    /**
     * Registers the module schema extensions the plugin runs at startup.
     *
     * <p>They are passed to migration when a restore target has no guild schema yet, so the
     * activity and admin tables are created by the same code path as a normal start. That
     * matters for two reasons: the load then finds every table it needs, and migration keeps
     * refusing to bootstrap empty core tables over leftover module tables. When the target
     * already has the core schema, the extensions are applied with {@link SchemaV4#ensure}
     * so a table added since the database was created is still created before the load.
     */
    public StorageManagementService withSchemaExtensions(Iterable<SchemaExtension> values) {
        List<SchemaExtension> copy = new ArrayList<SchemaExtension>();
        if (values != null) {
            for (SchemaExtension extension : values) {
                if (extension == null) {
                    throw new NullPointerException("extension");
                }
                copy.add(extension);
            }
        }
        this.extensions = copy;
        return this;
    }

    public SnapshotTables getTables() { return tables; }

    /** The controlled snapshot directory; never derived from caller input. */
    public Path snapshotDirectory() { return files.getDirectory(); }

    // ------------------------------------------------------------------ status

    /** Read-only description of a storage backend. */
    public SnapshotStorageStatus status(StorageConfig storage) {
        if (storage == null) {
            throw new NullPointerException("storage");
        }
        HikariDataSource source = null;
        try {
            source = open(storage);
            return importer().status(source);
        } finally {
            close(source);
        }
    }

    /** Lists the snapshot files available in the controlled directory. */
    public List<SnapshotFiles.Info> listSnapshots() {
        return files.list();
    }

    // ------------------------------------------------------------------ export

    /**
     * Exports the given storage into a new snapshot file.
     *
     * @param source   the storage to read; normally the running repository's configuration
     * @param baseName short label for the file name; never a path
     */
    public SnapshotExportResult export(StorageConfig source, String baseName) {
        if (source == null) {
            throw new NullPointerException("source");
        }
        HikariDataSource dataSource = null;
        try {
            dataSource = open(source);
            return new SnapshotExportResult(exporter().export(dataSource, files, baseName));
        } finally {
            close(dataSource);
        }
    }

    // ----------------------------------------------------------------- preview

    /**
     * Reads a snapshot from the controlled directory and validates it against a target.
     *
     * <p>When the target is a SQLite file that does not exist yet, the preview deliberately
     * does not open it: opening would create an empty database and make the path unusable
     * for the import that is supposed to follow. The report then describes the target as
     * "will be created" instead of reading it.
     */
    public SnapshotPreview preview(StorageConfig live, StorageConfig target, String fileName) {
        requireTarget(live, target);
        SnapshotDocument document = readSnapshot(fileName);
        if (isAbsentSqliteTarget(target)) {
            return plannedTargetPreview(target, document);
        }
        HikariDataSource dataSource = null;
        try {
            dataSource = open(target);
            SnapshotImporter importer = importer();
            SnapshotPreview inspected = importer.inspect(dataSource, document);
            SnapshotStorageStatus status = importer.status(dataSource);
            if (isFreshInitializableTarget(target, status, inspected)) {
                return freshRemotePreview(inspected, target);
            }
            return inspected;
        } finally {
            close(dataSource);
        }
    }

    /**
     * Previews the standard SQLite restore target for a snapshot without creating it.
     *
     * <p>This is the flow an operator confirms before a restore: the report states which file
     * would be created, what the snapshot contains, and whether the snapshot may be loaded.
     * If the restore file already exists it is inspected normally, so an existing database is
     * reported as non-empty rather than silently replaced.
     */
    public SnapshotPreview previewSqliteRestore(StorageConfig live, String safeName, String fileName) {
        Path candidate = files.restoreDatabaseCandidate(safeName);
        StorageConfig target = StorageConfig.sqlite(candidate);
        requireTarget(live, target);
        SnapshotDocument document = readSnapshot(fileName);
        if (!Files.exists(candidate)) {
            return plannedTargetPreview(target, document);
        }
        HikariDataSource dataSource = null;
        try {
            dataSource = open(target);
            return importer().inspect(dataSource, document);
        } finally {
            close(dataSource);
        }
    }

    /**
     * Describes a target that does not exist yet, without touching it.
     *
     * <p>Every check that does not need a live connection is still applied, so the operator
     * sees the snapshot's digest, versions and row counts before anything is written.
     */
    private SnapshotPreview plannedTargetPreview(StorageConfig target, SnapshotDocument document) {
        Map<String, Long> documentCounts = new LinkedHashMap<String, Long>();
        for (SnapshotDocument.Table table : document.getTables()) {
            documentCounts.put(table.getName(), Long.valueOf(table.getRows().size()));
        }
        List<String> warnings = new ArrayList<String>();
        warnings.add("目标库尚不存在，导入时会自动创建并建立 v4 结构: " + target.getSqlitePath());
        List<String> conflicts = new ArrayList<String>();
        if (!target.getSqlitePath().toAbsolutePath().normalize().getParent().toFile().canWrite()) {
            conflicts.add("目标库所在目录不可写: " + target.getSqlitePath().getParent());
        }
        return new SnapshotPreview(conflicts.isEmpty(), conflicts, warnings,
                "SQLite（待创建）", SnapshotDialect.SQLITE, false, true,
                documentCounts, Collections.<String, Long>emptyMap(), Collections.<String, Long>emptyMap(),
                document.getDigest(), document.getProductVersion(), document.getCreatedAt());
    }

    /**
     * A remote target may be a pre-created but completely empty database. In that case
     * {@link SnapshotImporter#inspect} quite correctly reports a missing schema, but the
     * configured restore flow is explicitly allowed to create that schema at confirmation
     * time. The preview must therefore expose the real next step instead of disabling the
     * confirmation button.
     */
    private boolean isFreshInitializableTarget(StorageConfig target, SnapshotStorageStatus status,
                                                SnapshotPreview inspected) {
        if (!target.isAllowNewDatabase() || status.isSchemaPresent() || status.isSchemaHistoryPresent()
                || !status.getTableCounts().isEmpty()
                || status.getMissingTables().size() != tables.asList().size()
                || !inspected.isTargetEmpty()) {
            return false;
        }
        if (inspected.getConflicts().isEmpty()) {
            return true;
        }
        return inspected.getConflicts().size() == 1
                && inspected.getConflicts().get(0).contains("缺少 v4 公会结构");
    }

    private SnapshotPreview freshRemotePreview(SnapshotPreview inspected, StorageConfig target) {
        List<String> warnings = new ArrayList<String>(inspected.getWarnings());
        warnings.add("目标数据库为空且允许初始化；确认导入时将创建 v4 核心表和已注册扩展表。"
                + "导入仍会再次校验摘要、空库状态和关系约束。");
        return new SnapshotPreview(true, Collections.<String>emptyList(), warnings,
                inspected.getTargetProduct(), inspected.getTargetDialect(), false, true,
                inspected.getDocumentCounts(), inspected.getTargetCounts(), inspected.getMissingTargetTables(),
                inspected.getDigest(), inspected.getProductVersion(), inspected.getCreatedAt());
    }

    private static boolean isAbsentSqliteTarget(StorageConfig target) {
        return target.getType() == StorageConfig.Type.SQLITE
                && target.getSqlitePath() != null
                && !Files.exists(target.getSqlitePath());
    }

    // ------------------------------------------------------------------ import

    /** Loads a snapshot into an empty, isolated target database. */
    public SnapshotImportResult importSnapshot(StorageConfig live, StorageConfig target, String fileName) {
        return importSnapshot(live, target, fileName, null);
    }

    /**
     * Loads a snapshot after confirming the exact digest the operator approved.
     *
     * <p>The digest is re-read from the file here, so replacing or editing the snapshot
     * between the preview and the confirmation is refused instead of silently loaded.
     *
     * <p>If the target has no guild schema yet it is created first, which is what makes the
     * "point the configuration at a fresh database" cut-over work. A target that already
     * has a non-v4 {@code guilds} table, or any guild rows at all, is refused.
     *
     * @param expectedDigest digest reported by the preview, or null to skip the confirmation
     */
    public SnapshotImportResult importSnapshot(StorageConfig live, StorageConfig target, String fileName,
                                               String expectedDigest) {
        requireTarget(live, target);
        SnapshotDocument document = readSnapshot(fileName);
        if (expectedDigest != null && !expectedDigest.equalsIgnoreCase(document.getDigest())) {
            throw new SnapshotException("快照在确认后已发生变化（期望摘要 " + expectedDigest
                    + "，实际 " + document.getDigest() + "），已拒绝导入。请重新预检。");
        }
        HikariDataSource dataSource = null;
        try {
            dataSource = open(target);
            ensureTargetSchema(target, dataSource);
            SnapshotPreview preview = importer().inspect(dataSource, document);
            if (!preview.isLoadable()) {
                throw new SnapshotException("导入预检未通过，已取消: " + preview.summary(), preview.getConflicts());
            }
            return importer().load(dataSource, document);
        } finally {
            close(dataSource);
        }
    }

    /** Loads a snapshot into the standard SQLite restore target, confirming the digest. */
    public SnapshotImportResult importSqliteRestore(StorageConfig live, String safeName, String fileName,
                                                    String expectedDigest) {
        Path candidate = files.restoreDatabaseCandidate(safeName);
        StorageConfig target = StorageConfig.sqlite(candidate);
        requireTarget(live, target);
        SnapshotDocument document = readSnapshot(fileName);
        if (expectedDigest != null && !expectedDigest.equalsIgnoreCase(document.getDigest())) {
            throw new SnapshotException("快照在确认后已发生变化（期望摘要 " + expectedDigest
                    + "，实际 " + document.getDigest() + "），已拒绝导入。请重新预检。");
        }
        HikariDataSource dataSource = null;
        try {
            dataSource = open(target);
            ensureTargetSchema(target, dataSource);
            SnapshotPreview preview = importer().inspect(dataSource, document);
            if (!preview.isLoadable()) {
                throw new SnapshotException("导入预检未通过，已取消: " + preview.summary(), preview.getConflicts());
            }
            return importer().load(dataSource, document);
        } finally {
            close(dataSource);
        }
    }

    /**
     * Builds a {@link StorageConfig} for a brand new SQLite restore database inside
     * {@code snapshots/restore}. The file must not already exist.
     */
    public StorageConfig sqliteRestoreTarget(String safeName) {
        return StorageConfig.sqlite(files.resolveRestoreDatabase(safeName));
    }

    // ------------------------------------------------------------------ internals

    private SnapshotDocument readSnapshot(String fileName) {
        Path path = files.resolveForRead(fileName);
        String text;
        try {
            text = new String(Files.readAllBytes(path), UTF_8);
        } catch (IOException exception) {
            throw new SnapshotException("无法读取快照文件 " + fileName + "。", exception);
        }
        return codec().read(text);
    }

    /**
     * Creates the v4 guild schema and every registered extension on a target that has none,
     * so a fresh database can receive a snapshot without starting a server on it.
     */
    private void ensureTargetSchema(StorageConfig target, HikariDataSource dataSource) {
        SnapshotStorageStatus status = importer().status(dataSource);
        if (status.isSchemaPresent()) {
            // The core layout exists, so only module tables added later can still be missing.
            try (Connection connection = dataSource.getConnection()) {
                SchemaV4.ensure(connection, DatabaseDialect.detect(connection), extensions);
            } catch (SQLException exception) {
                throw new SnapshotException("无法在目标库补齐附加表: " + exception.getMessage(), exception);
            }
            return;
        }
        if (!status.getMissingTables().contains(SnapshotTables.GUILDS)) {
            throw new SnapshotException("目标库已存在非 v4 结构的 guilds 表，请人工核实后再导入。");
        }
        // Extensions are passed so migration can refuse to create empty core tables over
        // leftover activity/admin tables instead of silently discarding that residue.
        new MigrationService(dataSource, target, clock, null, extensions).migrate();
    }

    private void requireTarget(StorageConfig live, StorageConfig target) {
        if (target == null) {
            throw new SnapshotException("请先配置独立的导入目标库。");
        }
        if (live != null && sameStorage(live, target)) {
            throw new SnapshotException("导入目标与当前正在运行的存储相同，已拒绝。"
                    + "请改用新的空库或受控恢复库，导入成功后再手工切换。");
        }
    }

    /**
     * Compares two configurations as storage destinations.
     *
     * <p>For server backends the driver is deliberately ignored: MySQL and MariaDB can reach
     * the same instance over different drivers, and PostgreSQL over another, so the
     * destination is identified by host, port and database alone. Treating a driver
     * difference as a different destination would let an import target the live database.
     */
    static boolean sameStorage(StorageConfig left, StorageConfig right) {
        if (left == null || right == null) {
            return false;
        }
        boolean leftSqlite = left.getType() == StorageConfig.Type.SQLITE;
        boolean rightSqlite = right.getType() == StorageConfig.Type.SQLITE;
        if (leftSqlite != rightSqlite) {
            return false;
        }
        if (leftSqlite) {
            Path leftPath = left.getSqlitePath();
            Path rightPath = right.getSqlitePath();
            if (leftPath == null || rightPath == null) {
                return false;
            }
            try {
                if (Files.exists(leftPath) && Files.exists(rightPath)) {
                    return Files.isSameFile(leftPath, rightPath);
                }
            } catch (IOException ignored) {
                // Fall through to the normalized comparison below.
            }
            return leftPath.toAbsolutePath().normalize().equals(rightPath.toAbsolutePath().normalize());
        }
        return equal(left.getHost(), right.getHost())
                && left.getPort() == right.getPort()
                && equal(left.getDatabase(), right.getDatabase());
    }

    private static boolean equal(String left, String right) {
        return left == null ? right == null : left.equals(right);
    }

    private HikariDataSource open(StorageConfig storage) {
        // A snapshot operation is a short, serial batch; a small pool keeps the footprint low
        // and avoids competing with the live writer's connections.
        return DataSourceFactory.create(storage.withMaximumPoolSize(2));
    }

    private static void close(HikariDataSource dataSource) {
        if (dataSource == null) {
            return;
        }
        try {
            dataSource.close();
        } catch (RuntimeException ignored) {
            // The operation has already produced its result or its failure.
        }
    }

    private SnapshotExporter exporter() {
        return new SnapshotExporter(tables, clock, productVersion);
    }

    private SnapshotImporter importer() {
        return new SnapshotImporter(tables, clock);
    }

    private SnapshotCodec codec() {
        return new SnapshotCodec(tables);
    }
}

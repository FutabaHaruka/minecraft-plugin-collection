package com.guild.persistence.snapshot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/**
 * Reads a consistent snapshot of every allowlisted table and writes it as snapshot YAML.
 *
 * <p>The read runs inside one transaction on one connection, so every table is observed at
 * the same point in time; a concurrent writer can never produce a snapshot whose member
 * rows disagree with its guild rows. The file is written to a temporary name in the
 * controlled directory and then moved into place, so an interrupted export cannot leave a
 * half-written snapshot that later looks valid.
 *
 * <p>This class never runs on the Bukkit primary thread: the caller schedules it on the
 * database worker.
 */
public final class SnapshotExporter {
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private final SnapshotTables tables;
    private final SnapshotCodec codec;
    private final Clock clock;
    private final String productVersion;

    public SnapshotExporter(SnapshotTables tables, Clock clock, String productVersion) {
        if (tables == null || clock == null || productVersion == null) {
            throw new NullPointerException(tables == null ? "tables" : clock == null ? "clock" : "productVersion");
        }
        this.tables = tables;
        this.codec = new SnapshotCodec(tables);
        this.clock = clock;
        this.productVersion = productVersion;
    }

    public SnapshotTables getTables() { return tables; }

    /** Reads every allowlisted table at one point in time on the caller's connection. */
    public SnapshotDocument read(Connection connection) throws SQLException {
        if (connection == null) {
            throw new NullPointerException("connection");
        }
        List<SnapshotDocument.Table> read = new ArrayList<SnapshotDocument.Table>();
        for (SnapshotTable registered : tables.asList()) {
            SnapshotDocument.Table table = readTable(connection, registered);
            if (table != null) {
                read.add(table);
            }
        }
        long createdAt = clock.millis();
        return new SnapshotDocument(SnapshotFormat.FORMAT_VERSION, SnapshotFormat.SCHEMA_VERSION,
                productVersion, createdAt, read, SnapshotCodec.digest(read));
    }

    /**
     * Exports the database behind {@code dataSource} into the controlled snapshot directory.
     *
     * @param baseName caller label used in the file name; never a path
     */
    public Result export(DataSource dataSource, SnapshotFiles files, String baseName) {
        if (dataSource == null || files == null) {
            throw new NullPointerException(dataSource == null ? "dataSource" : "files");
        }
        Path target = files.resolveForWrite(baseName, clock.millis());
        List<String> skipped = new ArrayList<String>();
        SnapshotDocument document;
        try (Connection connection = dataSource.getConnection()) {
            beginConsistentRead(connection);
            try {
                document = read(connection);
                for (SnapshotTable registered : tables.asList()) {
                    if (document.table(registered.getName()) == null) {
                        skipped.add(registered.getName());
                    }
                }
            } finally {
                endReadOnlyTransaction(connection);
            }
        } catch (SQLException exception) {
            throw new SnapshotException("导出快照时读取数据库失败: " + exception.getMessage(), exception);
        }
        String text = codec.write(document);
        String fileDigest = writeAtomically(target, text);
        return new Result(target, fileDigest, document, skipped);
    }

    private SnapshotDocument.Table readTable(Connection connection, SnapshotTable registered) throws SQLException {
        String name = registered.getName();
        if (!SnapshotJdbc.tableExists(connection, name)) {
            return null;
        }
        List<SnapshotJdbc.Column> columns = SnapshotJdbc.columns(connection, name);
        if (columns.isEmpty()) {
            throw new SnapshotException("表 " + name + " 没有任何列，无法导出。");
        }
        List<String> columnNames = new ArrayList<String>(columns.size());
        for (SnapshotJdbc.Column column : columns) {
            columnNames.add(column.getName());
        }

        List<String> keys;
        if (registered.getKeyColumns().isEmpty()) {
            keys = SnapshotJdbc.primaryKey(connection, name);
            if (keys.isEmpty()) {
                keys = new ArrayList<String>(columnNames);
            }
        } else {
            keys = new ArrayList<String>(registered.getKeyColumns());
        }
        for (String key : keys) {
            if (!columnNames.contains(key)) {
                throw new SnapshotException("表 " + name + " 的稳定键 " + key + " 在数据库中不存在，无法导出。");
            }
        }

        List<String> redacted = new ArrayList<String>();
        for (String column : registered.getRedactedColumns()) {
            if (columnNames.contains(column)) {
                redacted.add(column);
            }
        }

        String sql = selectSql(name, columnNames, keys);
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            ResultSet result = statement.executeQuery();
            try {
                while (result.next()) {
                    Map<String, Object> row = new java.util.LinkedHashMap<String, Object>();
                    for (int index = 0; index < columns.size(); index++) {
                        SnapshotJdbc.Column column = columns.get(index);
                        Object value = SnapshotJdbc.readValue(result, index + 1, column.getJdbcType());
                        if (redacted.contains(column.getName())) {
                            value = SnapshotJdbc.isTextual(column) ? "" : null;
                        }
                        row.put(column.getName(), value);
                    }
                    rows.add(row);
                }
            } finally {
                result.close();
            }
        } finally {
            statement.close();
        }
        return new SnapshotDocument.Table(name, columnNames, keys, redacted, rows);
    }

    private static String selectSql(String table, List<String> columns, List<String> keys) {
        SnapshotJdbc.requireIdentifier(table, "table");
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int index = 0; index < columns.size(); index++) {
            SnapshotJdbc.requireIdentifier(columns.get(index), "column");
            if (index > 0) {
                sql.append(',');
            }
            sql.append(columns.get(index));
        }
        sql.append(" FROM ").append(table);
        if (!keys.isEmpty()) {
            sql.append(" ORDER BY ");
            for (int index = 0; index < keys.size(); index++) {
                SnapshotJdbc.requireIdentifier(keys.get(index), "key column");
                if (index > 0) {
                    sql.append(',');
                }
                sql.append(keys.get(index));
            }
        }
        return sql.toString();
    }

    /**
     * Pins a single read view for the export.
     *
     * <p>Repeatable read is requested where the backend supports it; SQLite rejects the
     * level and already gives a stable snapshot for the duration of its transaction, so a
     * failure to set the level is not an error.
     */
    private static void beginConsistentRead(Connection connection) throws SQLException {
        connection.setAutoCommit(false);
        try {
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        } catch (SQLException ignored) {
            // SQLite and a few drivers only accept their own levels; the open transaction
            // still pins the read view.
        }
        try {
            connection.setReadOnly(true);
        } catch (SQLException ignored) {
            // Advisory only; the snapshot statements are SELECTs regardless.
        }
    }

    private static void endReadOnlyTransaction(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // The connection is closed immediately afterwards.
        }
        try {
            connection.setReadOnly(false);
        } catch (SQLException ignored) {
            // Some drivers refuse to reset the flag outside a transaction.
        }
        try {
            connection.setAutoCommit(true);
        } catch (SQLException ignored) {
            // Closing the connection releases the transaction either way.
        }
    }

    private static String writeAtomically(Path target, String text) {
        Path directory = target.getParent();
        Path temporary = null;
        try {
            temporary = Files.createTempFile(directory, ".snapshot-", ".tmp");
            Files.write(temporary, text.getBytes(UTF_8), StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            String digest = fileSha256(temporary);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            temporary = null;
            return digest;
        } catch (IOException exception) {
            throw new SnapshotException("写入快照文件失败: " + exception.getMessage(), exception);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // A leftover temporary file is ignored by the directory listing.
                }
            }
        }
    }

    private static String fileSha256(Path path) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            InputStream input = new DigestInputStream(Files.newInputStream(path), digest);
            try {
                byte[] buffer = new byte[8192];
                while (input.read(buffer) >= 0) {
                    // Reading the whole file is what produces the digest.
                }
            } finally {
                input.close();
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) {
                hex.append(String.format("%02x", Integer.valueOf(value & 0xff)));
            }
            return hex.toString();
        } catch (IOException exception) {
            throw new SnapshotException("计算快照文件 SHA-256 失败。", exception);
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("SHA-256 is required by the Java platform", exception);
        }
    }

    /** Outcome of a successful export. */
    public static final class Result {
        private final Path file;
        private final String fileSha256;
        private final SnapshotDocument document;
        private final List<String> skippedTables;

        Result(Path file, String fileSha256, SnapshotDocument document, List<String> skippedTables) {
            this.file = file;
            this.fileSha256 = fileSha256;
            this.document = document;
            this.skippedTables = Collections.unmodifiableList(new ArrayList<String>(skippedTables));
        }

        public Path getFile() { return file; }
        public String getFileSha256() { return fileSha256; }
        public SnapshotDocument getDocument() { return document; }

        /** Registered tables that do not exist in the source database. */
        public List<String> getSkippedTables() { return skippedTables; }

        public long getRowCount(String table) {
            SnapshotDocument.Table found = document.table(table);
            return found == null ? 0L : found.getRows().size();
        }
    }
}

package com.guild.persistence.snapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An immutable, self-describing snapshot of every allowlisted table.
 *
 * <p>Each table carries the column list, stable key and redaction list that were in force
 * when it was read, so a snapshot remains interpretable without consulting the source
 * database. Row values are limited to {@link String}, {@link Long}, {@link Boolean} and
 * {@code null}; nothing in a snapshot is ever turned into a live object.
 */
public final class SnapshotDocument {
    private final int formatVersion;
    private final int schemaVersion;
    private final String productVersion;
    private final long createdAt;
    private final List<Table> tables;
    private final String digest;

    public SnapshotDocument(int formatVersion, int schemaVersion, String productVersion, long createdAt,
                            List<Table> tables, String digest) {
        if (productVersion == null || tables == null || digest == null) {
            throw new NullPointerException(productVersion == null ? "productVersion"
                    : tables == null ? "tables" : "digest");
        }
        this.formatVersion = formatVersion;
        this.schemaVersion = schemaVersion;
        this.productVersion = productVersion;
        this.createdAt = createdAt;
        this.tables = Collections.unmodifiableList(new ArrayList<Table>(tables));
        this.digest = digest;
    }

    public int getFormatVersion() { return formatVersion; }
    public int getSchemaVersion() { return schemaVersion; }
    public String getProductVersion() { return productVersion; }
    public long getCreatedAt() { return createdAt; }
    public List<Table> getTables() { return tables; }
    public String getDigest() { return digest; }

    public Table table(String name) {
        for (Table table : tables) {
            if (table.getName().equals(name)) {
                return table;
            }
        }
        return null;
    }

    /** Total row count across every table. */
    public long totalRows() {
        long total = 0L;
        for (Table table : tables) {
            total += table.getRows().size();
        }
        return total;
    }

    /** One table's rows plus the metadata needed to reload them. */
    public static final class Table {
        private final String name;
        private final List<String> columns;
        private final List<String> keys;
        private final List<String> redacted;
        private final List<Map<String, Object>> rows;

        public Table(String name, List<String> columns, List<String> keys, List<String> redacted,
                     List<Map<String, Object>> rows) {
            if (name == null || columns == null || keys == null || redacted == null || rows == null) {
                throw new NullPointerException("Snapshot table fields must not be null");
            }
            this.name = name;
            this.columns = Collections.unmodifiableList(new ArrayList<String>(columns));
            this.keys = Collections.unmodifiableList(new ArrayList<String>(keys));
            this.redacted = Collections.unmodifiableList(new ArrayList<String>(redacted));
            this.rows = Collections.unmodifiableList(new ArrayList<Map<String, Object>>(rows));
        }

        public String getName() { return name; }
        public List<String> getColumns() { return columns; }
        public List<String> getKeys() { return keys; }
        public List<String> getRedacted() { return redacted; }
        public List<Map<String, Object>> getRows() { return rows; }

        /** Returns a copy with the rows replaced, used to canonicalize order before digesting. */
        public Table withRows(List<Map<String, Object>> replacement) {
            return new Table(name, columns, keys, redacted, replacement);
        }

        /** Builds a row map in declared column order, keeping only listed columns. */
        public Map<String, Object> newRow() {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            for (String column : columns) {
                row.put(column, null);
            }
            return row;
        }
    }
}

package com.guild.persistence.snapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only description of the database a snapshot operation is pointed at. */
public final class SnapshotStorageStatus {
    private final String product;
    private final SnapshotDialect dialect;
    private final boolean schemaPresent;
    private final boolean empty;
    private final Integer schemaVersion;
    private final boolean schemaHistoryPresent;
    private final Map<String, Long> tableCounts;
    private final List<String> missingTables;

    public SnapshotStorageStatus(String product, SnapshotDialect dialect, boolean schemaPresent, boolean empty,
                                 Integer schemaVersion, boolean schemaHistoryPresent,
                                 Map<String, Long> tableCounts, List<String> missingTables) {
        this.product = product;
        this.dialect = dialect;
        this.schemaPresent = schemaPresent;
        this.empty = empty;
        this.schemaVersion = schemaVersion;
        this.schemaHistoryPresent = schemaHistoryPresent;
        this.tableCounts = Collections.unmodifiableMap(new LinkedHashMap<String, Long>(tableCounts));
        this.missingTables = Collections.unmodifiableList(new ArrayList<String>(missingTables));
    }

    public String getProduct() { return product; }
    public SnapshotDialect getDialect() { return dialect; }
    public boolean isSchemaPresent() { return schemaPresent; }
    public boolean isEmpty() { return empty; }

    /** Highest applied guild schema version, or null when the history table is absent. */
    public Integer getSchemaVersion() { return schemaVersion; }

    /** True when the schema history table exists, even if it has no rows. */
    public boolean isSchemaHistoryPresent() { return schemaHistoryPresent; }

    public Map<String, Long> getTableCounts() { return tableCounts; }

    /** Registered tables that this database does not have. */
    public List<String> getMissingTables() { return missingTables; }

    public long getTotalRows() {
        long total = 0L;
        for (Long count : tableCounts.values()) {
            total += count.longValue();
        }
        return total;
    }

    public String summary() {
        return dialect.label() + "，结构" + (schemaPresent ? "v" + (schemaVersion == null ? "?" : schemaVersion) : "缺失")
                + "，共 " + getTotalRows() + " 行，表 " + tableCounts.size() + " 张";
    }
}

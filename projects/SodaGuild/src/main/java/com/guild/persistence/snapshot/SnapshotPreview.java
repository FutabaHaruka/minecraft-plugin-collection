package com.guild.persistence.snapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only result of inspecting a snapshot against a target database.
 *
 * <p>A preview never changes anything. It reports what the import would do, what it would
 * refuse, and which parts of the snapshot the target cannot currently hold, so an operator
 * can decide before any row is written.
 */
public final class SnapshotPreview {
    private final boolean loadable;
    private final List<String> conflicts;
    private final List<String> warnings;
    private final String targetProduct;
    private final SnapshotDialect targetDialect;
    private final boolean targetSchemaPresent;
    private final boolean targetEmpty;
    private final Map<String, Long> documentCounts;
    private final Map<String, Long> targetCounts;
    private final Map<String, Long> missingTargetTables;
    private final String digest;
    private final String productVersion;
    private final long createdAt;

    public SnapshotPreview(boolean loadable, List<String> conflicts, List<String> warnings,
                           String targetProduct, SnapshotDialect targetDialect,
                           boolean targetSchemaPresent, boolean targetEmpty,
                           Map<String, Long> documentCounts, Map<String, Long> targetCounts,
                           Map<String, Long> missingTargetTables,
                           String digest, String productVersion, long createdAt) {
        this.loadable = loadable;
        this.conflicts = Collections.unmodifiableList(new ArrayList<String>(conflicts));
        this.warnings = Collections.unmodifiableList(new ArrayList<String>(warnings));
        this.targetProduct = targetProduct;
        this.targetDialect = targetDialect;
        this.targetSchemaPresent = targetSchemaPresent;
        this.targetEmpty = targetEmpty;
        this.documentCounts = Collections.unmodifiableMap(new LinkedHashMap<String, Long>(documentCounts));
        this.targetCounts = Collections.unmodifiableMap(new LinkedHashMap<String, Long>(targetCounts));
        this.missingTargetTables = Collections.unmodifiableMap(new LinkedHashMap<String, Long>(missingTargetTables));
        this.digest = digest;
        this.productVersion = productVersion;
        this.createdAt = createdAt;
    }

    /** True when {@link SnapshotImporter#load} would proceed. */
    public boolean isLoadable() { return loadable; }

    /** Findings that block the import. */
    public List<String> getConflicts() { return conflicts; }

    /** Findings that do not block the import. */
    public List<String> getWarnings() { return warnings; }

    public String getTargetProduct() { return targetProduct; }
    public SnapshotDialect getTargetDialect() { return targetDialect; }

    /** True when the target already has the v4 guild tables. */
    public boolean isTargetSchemaPresent() { return targetSchemaPresent; }

    /** True when every allowlisted table in the target holds no rows. */
    public boolean isTargetEmpty() { return targetEmpty; }

    /** Rows the snapshot would insert, per table. */
    public Map<String, Long> getDocumentCounts() { return documentCounts; }

    /** Rows already present in the target, per table. */
    public Map<String, Long> getTargetCounts() { return targetCounts; }

    /** Registered tables the snapshot carries but the target does not have, with their row counts. */
    public Map<String, Long> getMissingTargetTables() { return missingTargetTables; }

    public String getDigest() { return digest; }
    public String getProductVersion() { return productVersion; }
    public long getCreatedAt() { return createdAt; }

    public long getTotalDocumentRows() {
        long total = 0L;
        for (Long count : documentCounts.values()) {
            total += count.longValue();
        }
        return total;
    }

    /** One-line Chinese summary suitable for a command or panel line. */
    public String summary() {
        StringBuilder text = new StringBuilder();
        text.append("目标 ").append(targetDialect.label());
        text.append("，结构").append(targetSchemaPresent ? "已存在" : "缺失");
        text.append("，").append(targetEmpty ? "空库" : "非空库");
        text.append("，快照共 ").append(getTotalDocumentRows()).append(" 行");
        text.append("，结论").append(loadable ? "可导入" : "不可导入");
        return text.toString();
    }
}

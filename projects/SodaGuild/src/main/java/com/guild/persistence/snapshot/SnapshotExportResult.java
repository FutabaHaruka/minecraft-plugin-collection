package com.guild.persistence.snapshot;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Admin-facing outcome of a snapshot export. */
public final class SnapshotExportResult {
    private final String fileName;
    private final Path file;
    private final String fileSha256;
    private final String dataDigest;
    private final String productVersion;
    private final long createdAt;
    private final long totalRows;
    private final Map<String, Long> tableCounts;
    private final List<String> skippedTables;

    public SnapshotExportResult(SnapshotExporter.Result result) {
        SnapshotDocument document = result.getDocument();
        this.file = result.getFile();
        this.fileName = result.getFile() == null ? "" : result.getFile().getFileName().toString();
        this.fileSha256 = result.getFileSha256();
        this.dataDigest = document.getDigest();
        this.productVersion = document.getProductVersion();
        this.createdAt = document.getCreatedAt();
        this.totalRows = document.totalRows();
        Map<String, Long> counts = new LinkedHashMap<String, Long>();
        for (SnapshotDocument.Table table : document.getTables()) {
            counts.put(table.getName(), Long.valueOf(table.getRows().size()));
        }
        this.tableCounts = Collections.unmodifiableMap(counts);
        this.skippedTables = Collections.unmodifiableList(new ArrayList<String>(result.getSkippedTables()));
    }

    /** Bare file name inside the controlled directory; the only value safe to show as an argument. */
    public String getFileName() { return fileName; }

    /** Absolute path, for the log line and for manual copying by the operator. */
    public Path getFile() { return file; }

    /** SHA-256 of the file bytes, suitable for a hand-off checksum. */
    public String getFileSha256() { return fileSha256; }

    /** SHA-256 over the canonical row set; the value stored inside the file. */
    public String getDataDigest() { return dataDigest; }

    public String getProductVersion() { return productVersion; }
    public long getCreatedAt() { return createdAt; }
    public long getTotalRows() { return totalRows; }
    public Map<String, Long> getTableCounts() { return tableCounts; }

    /** Registered tables that the source database does not have. */
    public List<String> getSkippedTables() { return skippedTables; }

    public String summary() {
        return "已导出 " + fileName + "，共 " + totalRows + " 行，SHA-256=" + fileSha256;
    }
}

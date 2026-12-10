package com.guild.persistence.snapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Outcome of a completed snapshot load. */
public final class SnapshotImportResult {
    private final Map<String, Long> loadedCounts;
    private final List<String> warnings;
    private final List<String> realignedIdentities;
    private final SnapshotDialect targetDialect;
    private final String digest;

    public SnapshotImportResult(Map<String, Long> loadedCounts, List<String> warnings,
                                List<String> realignedIdentities, SnapshotDialect targetDialect, String digest) {
        this.loadedCounts = Collections.unmodifiableMap(new LinkedHashMap<String, Long>(loadedCounts));
        this.warnings = Collections.unmodifiableList(new ArrayList<String>(warnings));
        this.realignedIdentities = Collections.unmodifiableList(new ArrayList<String>(realignedIdentities));
        this.targetDialect = targetDialect;
        this.digest = digest;
    }

    public Map<String, Long> getLoadedCounts() { return loadedCounts; }
    public List<String> getWarnings() { return warnings; }

    /** Identity columns whose next value was moved past the highest loaded identifier. */
    public List<String> getRealignedIdentities() { return realignedIdentities; }

    public SnapshotDialect getTargetDialect() { return targetDialect; }
    public String getDigest() { return digest; }

    public long getTotalRows() {
        long total = 0L;
        for (Long count : loadedCounts.values()) {
            total += count.longValue();
        }
        return total;
    }
}

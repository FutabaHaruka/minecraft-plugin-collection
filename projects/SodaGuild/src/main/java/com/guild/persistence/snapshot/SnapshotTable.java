package com.guild.persistence.snapshot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * One table that the snapshot layer is allowed to read and write.
 *
 * <p>Registering a table is the only way it can appear in a snapshot file: a table name
 * read from a file that is not registered here is treated as a conflict. Column names are
 * discovered from the live database at export time and then re-validated against the
 * target database at import time, so no identifier ever comes from the file unchecked.
 *
 * <p>{@code redactedColumns} are exported as an empty string and recorded in the file so
 * that a restore cannot resurrect a value the export deliberately withheld. They exist for
 * command templates and any other column whose contents must never travel in a snapshot.
 *
 * <p>{@code importRules} adjust a stored value while loading, and only for the documented
 * reconciliation case; see {@link ImportColumnRule}.
 */
public final class SnapshotTable {
    private static final String IDENTIFIER = "[a-z0-9_]{1,64}";

    private final String name;
    private final List<String> keyColumns;
    private final Set<String> redactedColumns;
    private final List<ImportColumnRule> importRules;

    private SnapshotTable(String name, List<String> keyColumns, Set<String> redactedColumns,
                          List<ImportColumnRule> importRules) {
        if (name == null || !name.matches(IDENTIFIER)) {
            throw new IllegalArgumentException("Snapshot table name must match " + IDENTIFIER + ": " + name);
        }
        for (String column : keyColumns) {
            requireIdentifier(column, "key column");
        }
        for (String column : redactedColumns) {
            requireIdentifier(column, "redacted column");
        }
        this.name = name;
        this.keyColumns = Collections.unmodifiableList(new ArrayList<String>(keyColumns));
        this.redactedColumns = Collections.unmodifiableSet(new LinkedHashSet<String>(redactedColumns));
        this.importRules = Collections.unmodifiableList(new ArrayList<ImportColumnRule>(importRules));
    }

    /** Registers a table whose stable key is discovered from the source primary key. */
    public static SnapshotTable of(String name) {
        return new SnapshotTable(name, Collections.<String>emptyList(), Collections.<String>emptySet(),
                Collections.<ImportColumnRule>emptyList());
    }

    /**
     * Registers a table with an explicit stable key.
     *
     * <p>Use this when the primary key is a local auto-increment column but a separate
     * unique column is the portable identity across databases; the explicit key then also
     * defines the canonical row order used by the digest.
     */
    public static SnapshotTable of(String name, String... keyColumns) {
        return new SnapshotTable(name, Arrays.asList(keyColumns), Collections.<String>emptySet(),
                Collections.<ImportColumnRule>emptyList());
    }

    /** Marks columns whose values must never be written into a snapshot file. */
    public SnapshotTable redact(String... columns) {
        List<String> redacted = new ArrayList<String>(this.redactedColumns);
        redacted.addAll(Arrays.asList(columns));
        return new SnapshotTable(name, keyColumns, new LinkedHashSet<String>(redacted), importRules);
    }

    /** Declares a value transformation applied while loading; ignored for unknown columns. */
    public SnapshotTable rule(ImportColumnRule value) {
        List<ImportColumnRule> rules = new ArrayList<ImportColumnRule>(this.importRules);
        rules.add(value);
        return new SnapshotTable(name, keyColumns, redactedColumns, rules);
    }

    public String getName() { return name; }

    /** Explicit stable key columns; empty means "derive from the source primary key". */
    public List<String> getKeyColumns() { return keyColumns; }

    public Set<String> getRedactedColumns() { return redactedColumns; }

    public List<ImportColumnRule> getImportRules() { return importRules; }

    private static void requireIdentifier(String value, String role) {
        if (value == null || !value.matches(IDENTIFIER)) {
            throw new IllegalArgumentException("Snapshot " + role + " must match " + IDENTIFIER + ": " + value);
        }
    }
}

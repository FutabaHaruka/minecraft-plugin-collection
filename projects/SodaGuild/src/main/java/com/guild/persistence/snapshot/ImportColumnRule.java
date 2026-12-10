package com.guild.persistence.snapshot;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * A documented value transformation applied to one column while a snapshot is loaded.
 *
 * <p>It exists for exactly one situation: a snapshot can capture a row whose external side
 * effect was already in flight. Reloading such a row unchanged would make it look dispatchable
 * again and could repeat a reward. The rule rewrites that state at load time so the restored
 * database starts in a reconciliation state instead.
 *
 * <p>Nothing here executes anything. A snapshot never carries a command to run; a rule only
 * maps one stored label to another stored label, and every change it makes is reported.
 */
public final class ImportColumnRule {
    private final String column;
    private final Set<String> passThrough;
    private final Map<String, String> transitions;
    private final String fallback;

    private ImportColumnRule(String column, Collection<String> passThrough,
                             Map<String, String> transitions, String fallback) {
        if (column == null || !column.matches("[a-z0-9_]{1,64}")) {
            throw new IllegalArgumentException("Import rule column must match [a-z0-9_]{1,64}: " + column);
        }
        this.column = column;
        this.passThrough = Collections.unmodifiableSet(new LinkedHashSet<String>(passThrough));
        this.transitions = Collections.unmodifiableMap(new LinkedHashMap<String, String>(transitions));
        this.fallback = fallback;
    }

    /**
     * Declares the allowed labels of a state column plus the labels that must change.
     *
     * @param passThrough labels stored unchanged
     * @param transitions label replacements applied on import
     * @param fallback    label used for any other stored value; null keeps it unchanged
     */
    public static ImportColumnRule states(String column, Collection<String> passThrough,
                                          Map<String, String> transitions, String fallback) {
        return new ImportColumnRule(column, passThrough, transitions, fallback);
    }

    public String getColumn() { return column; }

    /**
     * The value to store.
     *
     * <p>Null is preserved so a nullable column is not invented into existence.
     */
    public String apply(String value) {
        if (value == null) {
            return null;
        }
        String transition = transitions.get(value);
        if (transition != null) {
            return transition;
        }
        if (passThrough.contains(value)) {
            return value;
        }
        return fallback == null ? value : fallback;
    }

    /** True when {@link #apply} would change this value. */
    public boolean changes(String value) {
        return value != null && !value.equals(apply(value));
    }
}

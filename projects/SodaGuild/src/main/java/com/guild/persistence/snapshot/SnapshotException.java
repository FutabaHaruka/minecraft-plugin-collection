package com.guild.persistence.snapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Failure while reading, validating or loading a snapshot.
 *
 * <p>When the failure is a validation outcome rather than an I/O or JDBC error,
 * {@link #getConflicts()} carries the individual findings so the caller can show
 * every problem at once instead of only the first.
 */
public class SnapshotException extends RuntimeException {
    private final List<String> conflicts;

    public SnapshotException(String message) {
        super(message);
        this.conflicts = Collections.emptyList();
    }

    public SnapshotException(String message, Throwable cause) {
        super(message, cause);
        this.conflicts = Collections.emptyList();
    }

    public SnapshotException(String message, List<String> conflicts) {
        super(message);
        this.conflicts = conflicts == null ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(conflicts));
    }

    public List<String> getConflicts() {
        return conflicts;
    }
}

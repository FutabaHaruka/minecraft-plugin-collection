package com.guild.persistence;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Legacy data is unsafe to convert without an explicit operator decision. */
public final class MigrationConflictException extends PersistenceException {
    private final List<String> conflicts;

    public MigrationConflictException(List<String> conflicts) {
        super("Legacy v3 migration was not started: " + conflicts);
        this.conflicts = Collections.unmodifiableList(new ArrayList<String>(conflicts));
    }

    public List<String> getConflicts() {
        return conflicts;
    }
}

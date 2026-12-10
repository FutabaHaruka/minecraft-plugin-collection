package com.guild.persistence.snapshot;

/** Version constants shared by the snapshot writer and reader. */
public final class SnapshotFormat {
    /** Identifies the document type; a mismatched value is rejected outright. */
    public static final String FORMAT = "sodaguild-snapshot";

    /**
     * Layout version of the snapshot document itself. Bumped whenever the key set,
     * value encoding or table envelope changes shape.
     */
    public static final int FORMAT_VERSION = 1;

    /**
     * Guild database structure version the rows belong to. A snapshot may only be
     * loaded into a database of exactly this structure version, so a structure change
     * can never be silently reinterpreted.
     */
    public static final int SCHEMA_VERSION = 4;

    private SnapshotFormat() { }
}

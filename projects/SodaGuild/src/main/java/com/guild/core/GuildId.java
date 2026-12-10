package com.guild.core;

import java.io.Serializable;

/** Immutable database-safe guild identifier. */
public final class GuildId implements Comparable<GuildId>, Serializable {
    private static final long serialVersionUID = 1L;

    private final long value;

    public GuildId(long value) {
        this.value = value;
    }

    public static GuildId of(long value) {
        return new GuildId(value);
    }

    public long value() {
        return value;
    }

    public long asLong() {
        return value;
    }

    public long getValue() {
        return value;
    }

    @Override
    public int compareTo(GuildId other) {
        if (other == null) {
            throw new NullPointerException("other");
        }
        return Long.compare(value, other.value);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof GuildId && value == ((GuildId) other).value;
    }

    @Override
    public int hashCode() {
        return Long.valueOf(value).hashCode();
    }

    @Override
    public String toString() {
        return Long.toString(value);
    }
}

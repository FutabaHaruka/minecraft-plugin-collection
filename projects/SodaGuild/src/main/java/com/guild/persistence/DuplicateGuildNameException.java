package com.guild.persistence;

/** Raised when a color-free normalized guild name is already owned. */
public final class DuplicateGuildNameException extends PersistenceException {
    public DuplicateGuildNameException(String normalizedName) {
        super("Guild name is already in use: " + normalizedName);
    }
}

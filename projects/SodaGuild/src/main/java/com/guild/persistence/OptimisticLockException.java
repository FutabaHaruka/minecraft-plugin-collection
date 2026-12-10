package com.guild.persistence;

/** Raised when a mutation targets a guild row that no longer exists. */
public final class OptimisticLockException extends PersistenceException {
    public OptimisticLockException(long guildId) {
        super("Guild " + guildId + " was changed or deleted before it could be saved");
    }
}

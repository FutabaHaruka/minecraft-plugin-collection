package com.guild.bukkit.service;

/** Expected validation or state failure that can be safely shown to a command sender. */
public final class GuildServiceException extends RuntimeException {
    public GuildServiceException(String message) {
        super(message);
    }

    public GuildServiceException(String message, Throwable cause) {
        super(message, cause);
    }
}

package com.guild.core;

/** Thrown when a guild display name cannot be represented safely. */
public final class NameValidationException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    public NameValidationException(String message) {
        super(message);
    }

    public NameValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}

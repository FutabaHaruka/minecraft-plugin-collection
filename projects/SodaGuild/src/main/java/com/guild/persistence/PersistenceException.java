package com.guild.persistence;

/** Unchecked boundary exception for database failures. */
public class PersistenceException extends RuntimeException {
    public PersistenceException(String message) { super(message); }
    public PersistenceException(String message, Throwable cause) { super(message, cause); }

    /** The database may have committed, but JDBC did not acknowledge the outcome. */
    public static final class CommitUncertainException extends PersistenceException {
        public CommitUncertainException(Throwable cause) {
            super("Could not confirm whether the database transaction committed", cause);
        }
    }
}

package com.guild.persistence;

/** Terminal state of one persisted external reward item. */
public enum ActivityRewardState {
    /** Stored and ready to be executed, but no external action has been attempted yet. */
    PENDING,
    /** Claimed by the dispatcher immediately before the external action runs. */
    IN_PROGRESS,
    /** The external action is confirmed to have happened. */
    SUCCEEDED,
    /** The external action is confirmed not to have happened; safe to retry by an operator. */
    FAILED,
    /** The external action or its storage receipt is ambiguous; must never be replayed automatically. */
    UNCERTAIN;

    /** Only PENDING items may be claimed, so UNCERTAIN items are never picked up by an automatic replay. */
    public boolean isDispatchable() {
        return this == PENDING;
    }

    /** States that require an operator to inspect the reconciliation detail before anything else happens. */
    public boolean needsReconciliation() {
        return this == IN_PROGRESS || this == UNCERTAIN;
    }

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED;
    }

    /** Parses a stored value; an unknown or blank value degrades to {@link #UNCERTAIN} rather than replaying. */
    public static ActivityRewardState fromStored(String value) {
        if (value == null) { return UNCERTAIN; }
        try {
            return valueOf(value.trim());
        } catch (IllegalArgumentException exception) {
            return UNCERTAIN;
        }
    }
}

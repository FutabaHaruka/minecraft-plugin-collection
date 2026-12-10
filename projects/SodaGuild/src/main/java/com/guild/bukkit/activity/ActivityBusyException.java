package com.guild.bukkit.activity;

/**
 * Signals that a concurrent write for the same guild is already in flight, so the settlement was not
 * attempted. The runtime keeps the accumulated time and retries shortly; this is not a
 * reconciliation case.
 *
 * <p>A ledger implementation may either return
 * {@link ActivityLedgerPort.Outcome#REJECTED_BUSY} or throw this exception from
 * {@link ActivityLedgerPort#settle}; both are handled the same way.
 */
public class ActivityBusyException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public ActivityBusyException(String message) {
        super(message);
    }

    public ActivityBusyException(String message, Throwable cause) {
        super(message, cause);
    }
}

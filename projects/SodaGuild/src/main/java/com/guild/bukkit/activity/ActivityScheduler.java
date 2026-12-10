package com.guild.bukkit.activity;

/**
 * The single nearest-deadline timer the activity runtime uses.
 *
 * <p>Exactly one task is armed at a time, for the earliest of: a player's next tier, the next
 * calendar day, and the next periodic checkpoint. When nothing is tracked the task is cancelled
 * instead of ticking, so an idle server pays no scheduling cost.
 */
public interface ActivityScheduler {
    /** Schedules {@code task} once after {@code delayMillis} and returns its handle. */
    Handle schedule(long delayMillis, Runnable task);

    /** A cancellable armed task. */
    interface Handle {
        void cancel();
    }
}

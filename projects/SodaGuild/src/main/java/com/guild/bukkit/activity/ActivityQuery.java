package com.guild.bukkit.activity;

import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Read-only query API of the activity module, used by the player panel and the admin
 * reconciliation page. Every method is safe to call from the primary thread.
 */
public interface ActivityQuery {
    /** The cached main-thread status of one player; cheap enough for a GUI render. */
    Status status(UUID playerId);

    /** Loads the stored day report (granted and outstanding items) off the primary thread. */
    CompletableFuture<ActivityLedgerPort.DayReport> report(UUID playerId);

    /** Immutable status snapshot of one player for one day. */
    final class Status {
        private final boolean enabled;
        private final boolean tracking;
        private final long guildId;
        private final LocalDate day;
        private final int settledTiers;
        private final int tiersPerDay;
        private final long accumulatedMillis;
        private final long nextTierMillis;
        private final boolean limitReached;
        private final int intervalMinutes;

        public Status(boolean enabled, boolean tracking, long guildId, LocalDate day, int settledTiers,
                      int tiersPerDay, long accumulatedMillis, long nextTierMillis, boolean limitReached,
                      int intervalMinutes) {
            this.enabled = enabled;
            this.tracking = tracking;
            this.guildId = guildId;
            this.day = day;
            this.settledTiers = settledTiers;
            this.tiersPerDay = tiersPerDay;
            this.accumulatedMillis = accumulatedMillis;
            this.nextTierMillis = nextTierMillis;
            this.limitReached = limitReached;
            this.intervalMinutes = intervalMinutes;
        }

        public static Status disabled() {
            return new Status(false, false, 0L, null, 0, 0, 0L, -1L, false, 0);
        }

        public boolean isEnabled() {
            return enabled;
        }

        public boolean isTracking() {
            return tracking;
        }

        public long getGuildId() {
            return guildId;
        }

        public LocalDate getDay() {
            return day;
        }

        /** Settled tiers of the day; also the index of the tier that settles next. */
        public int getSettledTiers() {
            return settledTiers;
        }

        public int getTiersPerDay() {
            return tiersPerDay;
        }

        /** Online time already accumulated toward the next tier. */
        public long getAccumulatedMillis() {
            return accumulatedMillis;
        }

        /** Milliseconds until the next tier, or {@code -1} when nothing is scheduled. */
        public long getNextTierMillis() {
            return nextTierMillis;
        }

        public boolean isLimitReached() {
            return limitReached;
        }

        public int getIntervalMinutes() {
            return intervalMinutes;
        }
    }
}

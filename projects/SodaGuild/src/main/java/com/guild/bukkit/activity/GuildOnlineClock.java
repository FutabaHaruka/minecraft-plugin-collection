package com.guild.bukkit.activity;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Primary-thread online-time accounting for guild members.
 *
 * <p>Elapsed time is measured with a monotonic nanosecond source, never with the wall clock, so a
 * system clock correction can never create or destroy online time. Wall-clock instants are only
 * used to decide which calendar day a stretch of time belongs to.
 *
 * <p>Accumulated time is progress toward the <em>next</em> tier: {@link #consumeTier} subtracts one
 * interval and keeps the remainder, so a late scheduler run still settles every completed interval
 * instead of losing the surplus.
 */
public final class GuildOnlineClock {
    private static final long NANOS_PER_MILLI = 1000000L;

    /** One tracked player. Mutated only by the primary thread. */
    public static final class Tracked {
        private long guildId;
        private LocalDate day;
        private int settledTiers;
        private long accumulatedNanos;
        private long segmentStartNanos;
        private boolean running;

        private Tracked(long guildId, LocalDate day, int settledTiers, long accumulatedNanos) {
            this.guildId = guildId;
            this.day = day;
            this.settledTiers = settledTiers;
            this.accumulatedNanos = accumulatedNanos;
        }

        public long getGuildId() {
            return guildId;
        }

        public LocalDate getDay() {
            return day;
        }

        public int getSettledTiers() {
            return settledTiers;
        }

        /** True while the player's segment is running and time is being counted. */
        public boolean isRunning() {
            return running;
        }
    }

    private final Map<UUID, Tracked> tracked = new LinkedHashMap<UUID, Tracked>();

    public boolean isTracking(UUID playerId) {
        return playerId != null && tracked.containsKey(playerId);
    }

    public Tracked state(UUID playerId) {
        return playerId == null ? null : tracked.get(playerId);
    }

    public int size() {
        return tracked.size();
    }

    public List<UUID> trackedPlayers() {
        return new ArrayList<UUID>(tracked.keySet());
    }

    /**
     * Starts (or restarts) tracking with the progress restored from the ledger. The segment starts
     * running at {@code nowNanos}.
     */
    public Tracked track(UUID playerId, long guildId, LocalDate day, int settledTiers,
                         long accumulatedMillis, long nowNanos) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        if (day == null) {
            throw new NullPointerException("day");
        }
        Tracked entry = new Tracked(guildId, day, Math.max(0, settledTiers),
                Math.max(0L, accumulatedMillis) * NANOS_PER_MILLI);
        entry.segmentStartNanos = nowNanos;
        entry.running = true;
        tracked.put(playerId, entry);
        return entry;
    }

    public void untrack(UUID playerId) {
        if (playerId != null) {
            tracked.remove(playerId);
        }
    }

    public void clear() {
        tracked.clear();
    }

    /**
     * Adds the elapsed part of the running segment to the accumulator and restarts the segment at
     * {@code nowNanos}. Returns the accumulated milliseconds after folding.
     */
    public long fold(UUID playerId, long nowNanos) {
        Tracked entry = tracked.get(playerId);
        if (entry == null) {
            return 0L;
        }
        if (entry.running) {
            long elapsed = nowNanos - entry.segmentStartNanos;
            if (elapsed > 0L) {
                entry.accumulatedNanos += elapsed;
                entry.segmentStartNanos = nowNanos;
            }
        }
        return entry.accumulatedNanos / NANOS_PER_MILLI;
    }

    /** Folds the running segment and stops counting; used when a player leaves or goes offline. */
    public void pause(UUID playerId, long nowNanos) {
        Tracked entry = tracked.get(playerId);
        if (entry == null) {
            return;
        }
        fold(playerId, nowNanos);
        entry.running = false;
    }

    /** Resumes counting after {@link #pause}, keeping the accumulated progress. */
    public void resume(UUID playerId, long nowNanos) {
        Tracked entry = tracked.get(playerId);
        if (entry == null || entry.running) {
            return;
        }
        entry.segmentStartNanos = nowNanos;
        entry.running = true;
    }

    /**
     * Clears the un-settled time of the current guild while keeping the settled tier count. Used
     * when a member changes guild: the credited experience stays with the old guild, but the partial
     * progress toward the next tier does not follow the player.
     */
    public void resetProgress(UUID playerId, long guildId, long nowNanos) {
        Tracked entry = tracked.get(playerId);
        if (entry == null) {
            return;
        }
        entry.guildId = guildId;
        entry.accumulatedNanos = 0L;
        if (entry.running) {
            entry.segmentStartNanos = nowNanos;
        }
    }

    public void setSettledTiers(UUID playerId, int settledTiers) {
        Tracked entry = tracked.get(playerId);
        if (entry != null) {
            entry.settledTiers = Math.max(0, settledTiers);
        }
    }

    /** Accumulated milliseconds of the current segment, without mutating the entry. */
    public long accumulatedMillis(UUID playerId, long nowNanos) {
        Tracked entry = tracked.get(playerId);
        if (entry == null) {
            return 0L;
        }
        long accumulated = entry.accumulatedNanos;
        if (entry.running) {
            long elapsed = nowNanos - entry.segmentStartNanos;
            if (elapsed > 0L) {
                accumulated += elapsed;
            }
        }
        return accumulated / NANOS_PER_MILLI;
    }

    /**
     * Marks one completed interval as settled and keeps the remainder. The caller has already
     * verified the entry is due.
     */
    public void consumeTier(UUID playerId, long intervalNanos, long nowNanos) {
        Tracked entry = tracked.get(playerId);
        if (entry == null) {
            return;
        }
        fold(playerId, nowNanos);
        entry.accumulatedNanos -= intervalNanos;
        if (entry.accumulatedNanos < 0L) {
            entry.accumulatedNanos = 0L;
        }
        entry.settledTiers++;
    }

    /**
     * Moves every entry to a new calendar day. Time of the previous day is discarded, but the part
     * that already elapsed <em>after</em> the day boundary belongs to the new day and is kept. The
     * daily quota restarts and running segments keep counting from {@code nowNanos}.
     *
     * @param boundaryNanos the monotonic instant that corresponds to the day boundary
     */
    public void rollDay(LocalDate day, long boundaryNanos, long nowNanos) {
        if (day == null) {
            throw new NullPointerException("day");
        }
        for (Map.Entry<UUID, Tracked> entry : tracked.entrySet()) {
            Tracked value = entry.getValue();
            long afterBoundary = nowNanos - boundaryNanos;
            if (afterBoundary < 0L) {
                afterBoundary = 0L;
            }
            if (value.running) {
                value.segmentStartNanos = nowNanos;
                value.accumulatedNanos = afterBoundary;
            } else {
                value.accumulatedNanos = 0L;
            }
            value.settledTiers = 0;
            value.day = day;
        }
    }

    /**
     * Milliseconds until this player's next tier completes, or {@link Long#MAX_VALUE} when the
     * segment is paused and nothing is scheduled.
     */
    public long remainingMillis(UUID playerId, long intervalNanos, long nowNanos) {
        Tracked entry = tracked.get(playerId);
        if (entry == null || !entry.running) {
            return Long.MAX_VALUE;
        }
        long accumulated = entry.accumulatedNanos;
        long elapsed = nowNanos - entry.segmentStartNanos;
        if (elapsed > 0L) {
            accumulated += elapsed;
        }
        long remaining = intervalNanos - accumulated;
        if (remaining <= 0L) {
            return 0L;
        }
        return (remaining + NANOS_PER_MILLI - 1L) / NANOS_PER_MILLI;
    }

    /**
     * Removes and returns at most {@code limit} players that have at least one completed interval.
     * The caller consumes the tier, so a large batch is drained over several runs.
     */
    public List<UUID> takeDue(long intervalNanos, long nowNanos, int limit) {
        List<UUID> due = new ArrayList<UUID>();
        if (limit <= 0 || tracked.isEmpty()) {
            return due;
        }
        for (Iterator<Map.Entry<UUID, Tracked>> iterator = tracked.entrySet().iterator(); iterator.hasNext();) {
            Map.Entry<UUID, Tracked> entry = iterator.next();
            Tracked value = entry.getValue();
            if (!value.running) {
                continue;
            }
            long accumulated = value.accumulatedNanos;
            long elapsed = nowNanos - value.segmentStartNanos;
            if (elapsed > 0L) {
                accumulated += elapsed;
            }
            if (accumulated < intervalNanos) {
                continue;
            }
            due.add(entry.getKey());
            if (due.size() >= limit) {
                break;
            }
        }
        return due;
    }
}

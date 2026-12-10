package com.guild.bukkit.service;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Primary-thread command grant throttle. Claims deliberately outlive a quit/relog so repeated
 * join, respawn and level events inside one configured interval cannot re-run console commands.
 */
final class CommandThrottle {
    private final Map<UUID, Long> lastClaimAt = new HashMap<UUID, Long>();

    /** True when the player may receive commands again; a successful claim records the instant. */
    boolean claim(UUID playerId, long nowMillis, long intervalMillis) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        if (intervalMillis <= 0L) {
            throw new IllegalArgumentException("intervalMillis must be positive");
        }
        if (!isAllowed(playerId, nowMillis, intervalMillis)) {
            return false;
        }
        lastClaimAt.put(playerId, Long.valueOf(nowMillis));
        return true;
    }

    /** Read-only view of {@link #claim(UUID, long, long)} without recording a claim. */
    boolean isAllowed(UUID playerId, long nowMillis, long intervalMillis) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        if (intervalMillis <= 0L) {
            throw new IllegalArgumentException("intervalMillis must be positive");
        }
        Long previous = lastClaimAt.get(playerId);
        if (previous == null) {
            return true;
        }
        long elapsed = nowMillis - previous.longValue();
        // A backwards clock jump must not block a player forever.
        return elapsed < 0L || elapsed >= intervalMillis;
    }

    void forget(UUID playerId) {
        if (playerId != null) {
            lastClaimAt.remove(playerId);
        }
    }

    void clear() {
        lastClaimAt.clear();
    }

    int size() {
        return lastClaimAt.size();
    }

    /** Drops claims older than the retention window so offline players cannot accumulate. */
    int prune(long nowMillis, long retentionMillis) {
        if (lastClaimAt.isEmpty()) {
            return 0;
        }
        if (retentionMillis <= 0L) {
            int removed = lastClaimAt.size();
            lastClaimAt.clear();
            return removed;
        }
        int removed = 0;
        for (Iterator<Map.Entry<UUID, Long>> iterator = lastClaimAt.entrySet().iterator(); iterator.hasNext();) {
            Map.Entry<UUID, Long> entry = iterator.next();
            if (nowMillis - entry.getValue().longValue() >= retentionMillis) {
                iterator.remove();
                removed++;
            }
        }
        return removed;
    }
}

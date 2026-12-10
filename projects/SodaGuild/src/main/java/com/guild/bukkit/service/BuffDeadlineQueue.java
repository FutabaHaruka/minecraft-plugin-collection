package com.guild.bukkit.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Primary-thread bookkeeping of per-player buff deadlines. It holds no Bukkit state, so the
 * scheduling rules (nearest deadline, bounded due batches) are unit testable.
 */
final class BuffDeadlineQueue {
    private final Map<UUID, Long> deadlines = new HashMap<UUID, Long>();

    void schedule(UUID playerId, long deadlineMillis) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        deadlines.put(playerId, Long.valueOf(deadlineMillis));
    }

    void clear(UUID playerId) {
        if (playerId != null) {
            deadlines.remove(playerId);
        }
    }

    void clearAll() {
        deadlines.clear();
    }

    boolean isEmpty() {
        return deadlines.isEmpty();
    }

    int size() {
        return deadlines.size();
    }

    /** The scheduled deadline of one player, or {@code null} when nothing is scheduled. */
    Long deadlineOf(UUID playerId) {
        return deadlines.get(playerId);
    }

    /** Earliest scheduled deadline, or {@link Long#MAX_VALUE} when the queue is empty. */
    long nearestDeadline() {
        long nearest = Long.MAX_VALUE;
        for (Long deadline : deadlines.values()) {
            long candidate = deadline.longValue();
            if (candidate < nearest) {
                nearest = candidate;
            }
        }
        return nearest;
    }

    /**
     * Removes and returns at most {@code limit} players whose deadline is due, earliest first.
     * The caller re-schedules them, so a large batch is drained over several ticks instead of
     * blocking the primary thread in a single pass.
     */
    List<UUID> takeDue(long nowMillis, int limit) {
        List<UUID> due = new ArrayList<UUID>();
        if (limit <= 0 || deadlines.isEmpty()) {
            return due;
        }
        for (Iterator<Map.Entry<UUID, Long>> iterator = deadlines.entrySet().iterator(); iterator.hasNext();) {
            Map.Entry<UUID, Long> entry = iterator.next();
            if (entry.getValue().longValue() > nowMillis) {
                continue;
            }
            due.add(entry.getKey());
            iterator.remove();
            if (due.size() >= limit) {
                break;
            }
        }
        return due;
    }
}

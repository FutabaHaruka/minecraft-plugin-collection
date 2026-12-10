package com.guild.bukkit.service;

import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GuildBuffScheduleTest {
    @Test
    public void reportsNearestDeadlineAndDropsClearedEntries() {
        BuffDeadlineQueue queue = new BuffDeadlineQueue();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        assertEquals(Long.MAX_VALUE, queue.nearestDeadline());

        queue.schedule(first, 5000L);
        queue.schedule(second, 2000L);
        assertEquals(2000L, queue.nearestDeadline());

        queue.clear(second);
        assertEquals(5000L, queue.nearestDeadline());
        assertNull(queue.deadlineOf(second));
        assertEquals(Long.valueOf(5000L), queue.deadlineOf(first));

        queue.clearAll();
        assertTrue(queue.isEmpty());
        assertEquals(Long.MAX_VALUE, queue.nearestDeadline());
    }

    @Test
    public void takesDueEntriesInBoundedBatchesAndKeepsFutureOnes() {
        BuffDeadlineQueue queue = new BuffDeadlineQueue();
        UUID early = UUID.randomUUID();
        UUID middle = UUID.randomUUID();
        UUID late = UUID.randomUUID();
        queue.schedule(early, 1000L);
        queue.schedule(middle, 1000L);
        queue.schedule(late, 9000L);

        List<UUID> firstBatch = queue.takeDue(1000L, 1);
        assertEquals(1, firstBatch.size());
        assertEquals(2, queue.size());

        List<UUID> secondBatch = queue.takeDue(1000L, 8);
        assertEquals(1, secondBatch.size());
        // Only the future entry survives both due batches.
        assertEquals(1, queue.size());
        assertEquals(Long.valueOf(9000L), queue.deadlineOf(late));

        List<UUID> finalBatch = queue.takeDue(10000L, 8);
        assertEquals(1, finalBatch.size());
        assertEquals(late, finalBatch.get(0));
        assertTrue(queue.isEmpty());
    }

    @Test
    public void ignoresNonPositiveBatchLimit() {
        BuffDeadlineQueue queue = new BuffDeadlineQueue();
        queue.schedule(UUID.randomUUID(), 1L);
        assertTrue(queue.takeDue(5000L, 0).isEmpty());
        assertEquals(1, queue.size());
    }

    @Test
    public void throttlesRepeatedClaimsInsideOneInterval() {
        CommandThrottle throttle = new CommandThrottle();
        UUID playerId = UUID.randomUUID();

        assertTrue(throttle.claim(playerId, 10000L, 30000L));
        assertFalse(throttle.claim(playerId, 10001L, 30000L));
        assertFalse(throttle.isAllowed(playerId, 39999L, 30000L));
        assertTrue(throttle.isAllowed(playerId, 40000L, 30000L));
        assertTrue(throttle.claim(playerId, 40000L, 30000L));
    }

    @Test
    public void keepsClaimsAcrossRelogUntilTheIntervalElapsed() {
        CommandThrottle throttle = new CommandThrottle();
        UUID playerId = UUID.randomUUID();
        assertTrue(throttle.claim(playerId, 0L, 60000L));

        // A quit only forgets scheduling state; the claim must survive a fast relog.
        throttle.forget(UUID.randomUUID());
        assertFalse(throttle.claim(playerId, 30000L, 60000L));
        assertTrue(throttle.claim(playerId, 60000L, 60000L));
    }

    @Test
    public void prunesClaimsPastTheRetentionWindow() {
        CommandThrottle throttle = new CommandThrottle();
        UUID stale = UUID.randomUUID();
        UUID fresh = UUID.randomUUID();
        throttle.claim(stale, 0L, 60000L);
        throttle.claim(fresh, 3590000L, 60000L);

        assertEquals(1, throttle.prune(3600000L, 3600000L));
        assertEquals(1, throttle.size());
        // The pruned claim is gone, so the same player may be granted again immediately.
        assertTrue(throttle.claim(stale, 3600000L, 60000L));
        // The retained claim keeps its own interval.
        assertFalse(throttle.claim(fresh, 3600000L, 60000L));
    }

    @Test
    public void backwardsClockJumpDoesNotBlockForever() {
        CommandThrottle throttle = new CommandThrottle();
        UUID playerId = UUID.randomUUID();
        assertTrue(throttle.claim(playerId, 100000L, 60000L));
        assertTrue(throttle.isAllowed(playerId, 1000L, 60000L));
    }
}

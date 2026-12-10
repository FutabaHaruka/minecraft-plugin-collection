package com.guild.bukkit.activity;

import org.junit.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GuildOnlineClockTest {
    private static final long MINUTE_NANOS = 60000000000L;
    private static final long MINUTE_MILLIS = 60000L;
    private static final LocalDate DAY = LocalDate.of(2024, 1, 15);
    private static final UUID PLAYER = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Test
    public void accumulatesOnlyWhileRunning() {
        GuildOnlineClock clock = new GuildOnlineClock();
        clock.track(PLAYER, 7L, DAY, 0, 0L, 0L);
        assertEquals(10L * MINUTE_MILLIS, clock.accumulatedMillis(PLAYER, 10L * MINUTE_NANOS));

        clock.pause(PLAYER, 10L * MINUTE_NANOS);
        // Paused time is not counted.
        assertEquals(10L * MINUTE_MILLIS, clock.accumulatedMillis(PLAYER, 90L * MINUTE_NANOS));

        clock.resume(PLAYER, 90L * MINUTE_NANOS);
        assertEquals(20L * MINUTE_MILLIS, clock.accumulatedMillis(PLAYER, 100L * MINUTE_NANOS));
    }

    @Test
    public void remainingMillisCountsDownToTheNextTier() {
        GuildOnlineClock clock = new GuildOnlineClock();
        clock.track(PLAYER, 7L, DAY, 0, 0L, 0L);
        assertEquals(30L * MINUTE_MILLIS, clock.remainingMillis(PLAYER, 30L * MINUTE_NANOS, 0L));
        assertEquals(20L * MINUTE_MILLIS, clock.remainingMillis(PLAYER, 30L * MINUTE_NANOS, 10L * MINUTE_NANOS));
        assertEquals(0L, clock.remainingMillis(PLAYER, 30L * MINUTE_NANOS, 40L * MINUTE_NANOS));
    }

    @Test
    public void pausedEntryHasNoDeadline() {
        GuildOnlineClock clock = new GuildOnlineClock();
        clock.track(PLAYER, 7L, DAY, 0, 0L, 0L);
        clock.pause(PLAYER, 0L);
        assertEquals(Long.MAX_VALUE, clock.remainingMillis(PLAYER, 30L * MINUTE_NANOS, 60L * MINUTE_NANOS));
        assertTrue(clock.takeDue(30L * MINUTE_NANOS, 60L * MINUTE_NANOS, 10).isEmpty());
    }

    /** A late run still settles every completed interval; the surplus is kept, not discarded. */
    @Test
    public void consumeTierKeepsTheRemainder() {
        GuildOnlineClock clock = new GuildOnlineClock();
        clock.track(PLAYER, 7L, DAY, 0, 0L, 0L);
        clock.consumeTier(PLAYER, 30L * MINUTE_NANOS, 45L * MINUTE_NANOS);
        assertEquals(1, clock.state(PLAYER).getSettledTiers());
        assertEquals(15L * MINUTE_MILLIS, clock.accumulatedMillis(PLAYER, 45L * MINUTE_NANOS));
        assertEquals(15L * MINUTE_MILLIS, clock.remainingMillis(PLAYER, 30L * MINUTE_NANOS, 45L * MINUTE_NANOS));
    }

    @Test
    public void takeDueRespectsTheBatchLimit() {
        GuildOnlineClock clock = new GuildOnlineClock();
        UUID first = UUID.fromString("22222222-2222-2222-2222-222222222222");
        UUID second = UUID.fromString("33333333-3333-3333-3333-333333333333");
        clock.track(PLAYER, 7L, DAY, 0, 0L, 0L);
        clock.track(first, 7L, DAY, 0, 0L, 0L);
        clock.track(second, 7L, DAY, 0, 0L, 0L);
        List<UUID> due = clock.takeDue(30L * MINUTE_NANOS, 30L * MINUTE_NANOS, 2);
        assertEquals(2, due.size());
    }

    /** A guild change drops the un-settled time but keeps the settled tier count. */
    @Test
    public void resetProgressKeepsSettledTiersAndClearsTime() {
        GuildOnlineClock clock = new GuildOnlineClock();
        clock.track(PLAYER, 7L, DAY, 1, 10L * MINUTE_MILLIS, 0L);
        clock.resetProgress(PLAYER, 8L, 0L);
        assertEquals(8L, clock.state(PLAYER).getGuildId());
        assertEquals(1, clock.state(PLAYER).getSettledTiers());
        assertEquals(0L, clock.accumulatedMillis(PLAYER, 0L));
    }

    @Test
    public void rollDayClearsTimeAndQuotaAndKeepsRunning() {
        GuildOnlineClock clock = new GuildOnlineClock();
        clock.track(PLAYER, 7L, DAY, 3, 20L * MINUTE_MILLIS, 0L);
        // The day boundary is exactly at 25 minutes; nothing has elapsed after it yet.
        clock.rollDay(DAY.plusDays(1), 25L * MINUTE_NANOS, 25L * MINUTE_NANOS);
        GuildOnlineClock.Tracked tracked = clock.state(PLAYER);
        assertEquals(DAY.plusDays(1), tracked.getDay());
        assertEquals(0, tracked.getSettledTiers());
        assertEquals(0L, clock.accumulatedMillis(PLAYER, 25L * MINUTE_NANOS));
        assertTrue(tracked.isRunning());
        // The new day counts from the boundary.
        assertEquals(5L * MINUTE_MILLIS, clock.accumulatedMillis(PLAYER, 30L * MINUTE_NANOS));
    }

    /** Time that already elapsed after the boundary belongs to the new day. */
    @Test
    public void rollDayKeepsThePartThatElapsedAfterTheBoundary() {
        GuildOnlineClock clock = new GuildOnlineClock();
        clock.track(PLAYER, 7L, DAY, 2, 10L * MINUTE_MILLIS, 0L);
        // Boundary at 20 minutes, now at 27 minutes: 7 minutes belong to the new day.
        clock.rollDay(DAY.plusDays(1), 20L * MINUTE_NANOS, 27L * MINUTE_NANOS);
        assertEquals(0, clock.state(PLAYER).getSettledTiers());
        assertEquals(7L * MINUTE_MILLIS, clock.accumulatedMillis(PLAYER, 27L * MINUTE_NANOS));
        assertEquals(23L * MINUTE_MILLIS, clock.remainingMillis(PLAYER, 30L * MINUTE_NANOS, 27L * MINUTE_NANOS));
    }

    @Test
    public void untrackRemovesTheEntry() {
        GuildOnlineClock clock = new GuildOnlineClock();
        clock.track(PLAYER, 7L, DAY, 0, 0L, 0L);
        clock.untrack(PLAYER);
        assertFalse(clock.isTracking(PLAYER));
        assertNull(clock.state(PLAYER));
        assertEquals(0, clock.size());
    }

    @Test
    public void foldDoesNothingWhenTimeDoesNotAdvance() {
        GuildOnlineClock clock = new GuildOnlineClock();
        clock.track(PLAYER, 7L, DAY, 0, 0L, 10L * MINUTE_NANOS);
        assertEquals(0L, clock.fold(PLAYER, 5L * MINUTE_NANOS));
        assertNotNull(clock.state(PLAYER));
    }
}

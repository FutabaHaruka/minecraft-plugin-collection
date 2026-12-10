package com.guild.bukkit.activity;

import org.junit.Before;
import org.junit.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Application-level lifecycle tests: start, adopt, settle, pause, guild change, midnight rollover,
 * checkpoint and shutdown, all driven through the public runtime API with no Bukkit server.
 */
public class ActivityRuntimeTest {
    private static final UUID PLAYER = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444");
    private static final long GUILD_ID = 7L;
    private static final long MINUTE_MILLIS = 60000L;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Executor DIRECT = new Executor() {
        @Override
        public void execute(Runnable command) {
            command.run();
        }
    };

    private ActivityTestSupport.FakeScheduler scheduler;
    private ActivityTestSupport.FakeLedger ledger;
    private ActivityTestSupport.FakeGuildLookup guilds;
    private ActivityTestSupport.FakeActions actions;
    private ActivityTestSupport.RecordingNotifier notifier;
    private ActivityTestSupport.FakeTime time;

    @Before
    public void setUp() {
        scheduler = new ActivityTestSupport.FakeScheduler();
        ledger = new ActivityTestSupport.FakeLedger();
        guilds = new ActivityTestSupport.FakeGuildLookup();
        actions = new ActivityTestSupport.FakeActions();
        notifier = new ActivityTestSupport.RecordingNotifier();
        time = new ActivityTestSupport.FakeTime(midday());
    }

    @Test
    public void startAdoptsAnOnlineMemberAndSettlesTheFirstTier() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);

        runtime.start();
        assertTrue(runtime.isRunning());
        assertTrue(runtime.status(PLAYER).isTracking());

        advanceAndRun(runtime, 30L * MINUTE_MILLIS);

        assertEquals(1, ledger.settlements.size());
        assertEquals(1, ledger.settlements.get(0).getTier());
        assertEquals(GUILD_ID, ledger.settlements.get(0).getGuildId());
        assertEquals(50L, ledger.guildExperience);
        assertEquals(1, runtime.status(PLAYER).getSettledTiers());
        assertEquals(1, notifier.count("tier:1/4"));
    }

    /** A player without a guild never accrues time. */
    @Test
    public void doesNotCountBeforeJoiningAGuild() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.goOnline(PLAYER);

        runtime.start();
        assertFalse(runtime.status(PLAYER).isTracking());
        advanceAndRun(runtime, 90L * MINUTE_MILLIS);

        assertTrue(ledger.settlements.isEmpty());
        assertEquals(0L, ledger.guildExperience);
    }

    @Test
    public void settlesEveryIntervalUntilTheDailyLimitAndNotifiesOnce() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        for (int tier = 1; tier <= 4; tier++) {
            advanceAndRun(runtime, 30L * MINUTE_MILLIS);
            assertEquals(tier, runtime.status(PLAYER).getSettledTiers());
        }
        assertEquals(4, ledger.settlements.size());
        assertEquals(200L, ledger.guildExperience);
        assertEquals(1, notifier.count("limit:4"));

        // The cap holds: further online time grants nothing more today.
        advanceAndRun(runtime, 120L * MINUTE_MILLIS);
        assertEquals(4, ledger.settlements.size());
        assertEquals(200L, ledger.guildExperience);
        assertEquals(1, notifier.count("limit:4"));
        assertTrue(runtime.status(PLAYER).isLimitReached());
    }

    /** 45 minutes must settle one tier and keep the 15 minute surplus for the next one. */
    @Test
    public void keepsTheSurplusBetweenTiers() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        advanceAndRun(runtime, 45L * MINUTE_MILLIS);
        assertEquals(1, runtime.status(PLAYER).getSettledTiers());
        assertEquals(15L * MINUTE_MILLIS, runtime.status(PLAYER).getAccumulatedMillis());

        advanceAndRun(runtime, 15L * MINUTE_MILLIS);
        assertEquals(2, runtime.status(PLAYER).getSettledTiers());
        assertEquals(100L, ledger.guildExperience);
    }

    @Test
    public void quitPausesAndASameGuildRejoinKeepsTheProgress() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        advanceAndRun(runtime, 20L * MINUTE_MILLIS);
        runtime.onPlayerQuit(PLAYER);
        guilds.goOffline(PLAYER);
        assertEquals(20L * MINUTE_MILLIS, runtime.status(PLAYER).getAccumulatedMillis());

        // Offline time is not counted.
        time.advance(120L * MINUTE_MILLIS);
        assertEquals(20L * MINUTE_MILLIS, runtime.status(PLAYER).getAccumulatedMillis());

        guilds.goOnline(PLAYER);
        runtime.onPlayerJoin(PLAYER);
        advanceAndRun(runtime, 10L * MINUTE_MILLIS);
        assertEquals(1, runtime.status(PLAYER).getSettledTiers());
    }

    /** A guild change drops the un-settled time but keeps the settled tier count. */
    @Test
    public void guildChangeDropsPartialTimeAndKeepsSettledTiers() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        advanceAndRun(runtime, 30L * MINUTE_MILLIS);
        assertEquals(1, runtime.status(PLAYER).getSettledTiers());

        advanceAndRun(runtime, 20L * MINUTE_MILLIS);
        assertEquals(20L * MINUTE_MILLIS, runtime.status(PLAYER).getAccumulatedMillis());

        guilds.put(PLAYER, 9L);
        runtime.onGuildMembershipChanged(PLAYER);
        assertEquals(9L, runtime.status(PLAYER).getGuildId());
        assertEquals(1, runtime.status(PLAYER).getSettledTiers());
        assertEquals(0L, runtime.status(PLAYER).getAccumulatedMillis());

        advanceAndRun(runtime, 30L * MINUTE_MILLIS);
        assertEquals(2, runtime.status(PLAYER).getSettledTiers());
        assertEquals(9L, ledger.settlements.get(1).getGuildId());
    }

    /** Crossing midnight splits the time and restarts the daily quota. */
    @Test
    public void midnightSplitsTimeAndResetsTheQuota() {
        time = new ActivityTestSupport.FakeTime(local(2024, 1, 15, 23, 40));
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        // 00:10 the next day. The 20 minutes before midnight do not complete a tier and the partial
        // progress does not carry over; only the 10 minutes after midnight belong to the new day.
        advanceAndRun(runtime, 30L * MINUTE_MILLIS);
        assertEquals(0, runtime.status(PLAYER).getSettledTiers());
        assertEquals(LocalDate.of(2024, 1, 16), runtime.status(PLAYER).getDay());
        assertEquals(10L * MINUTE_MILLIS, runtime.status(PLAYER).getAccumulatedMillis());

        advanceAndRun(runtime, 20L * MINUTE_MILLIS);
        assertEquals(1, runtime.status(PLAYER).getSettledTiers());
    }

    @Test
    public void checkpointPersistsAccumulatedProgress() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        advanceAndRun(runtime, 10L * MINUTE_MILLIS);
        runtime.checkpointNow();

        assertFalse(ledger.checkpoints.isEmpty());
        ActivityLedgerPort.Progress saved = ledger.checkpoints.get(ledger.checkpoints.size() - 1);
        assertEquals(PLAYER, saved.getPlayerId());
        assertEquals(GUILD_ID, saved.getGuildId());
        assertEquals(10L * MINUTE_MILLIS, saved.getAccumulatedMillis());
    }

    /** Shutdown must save the tail immediately and release the timer. */
    @Test
    public void stopCheckpointsTheTailAndReleasesTheTimer() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();
        advanceAndRun(runtime, 10L * MINUTE_MILLIS);
        int before = ledger.checkpoints.size();

        runtime.stop();

        assertFalse(runtime.isRunning());
        assertFalse(scheduler.isArmed());
        assertTrue(ledger.checkpoints.size() > before);
        assertEquals(10L * MINUTE_MILLIS,
                ledger.checkpoints.get(ledger.checkpoints.size() - 1).getAccumulatedMillis());
    }

    @Test
    public void disabledSettingsNeverTrackOrSettle() {
        ActivityRuntime runtime = runtime(ActivitySettings.disabled());
        guilds.join(PLAYER, GUILD_ID);

        runtime.start();
        assertFalse(runtime.isRunning());
        assertFalse(runtime.status(PLAYER).isEnabled());
        assertFalse(scheduler.isArmed());

        advanceAndRun(runtime, 120L * MINUTE_MILLIS);
        assertTrue(ledger.settlements.isEmpty());
    }

    @Test
    public void unavailableLedgerKeepsTheModuleOff() {
        ledger.available = false;
        ledger.reason = "缺少活动表";
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);

        runtime.start();
        assertFalse(runtime.isRunning());
        assertFalse(scheduler.isArmed());
        advanceAndRun(runtime, 60L * MINUTE_MILLIS);
        assertTrue(ledger.settlements.isEmpty());
    }

    /** A failed progress read is retried on a later run instead of dropping the player forever. */
    @Test
    public void retriesTheProgressReadAfterAFailure() {
        ledger.failLoadsRemaining = 1;
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);

        runtime.start();
        assertFalse(runtime.status(PLAYER).isTracking());
        assertTrue(scheduler.isArmed());

        advanceAndRun(runtime, 60L * MINUTE_MILLIS);
        assertTrue(runtime.status(PLAYER).isTracking());

        advanceAndRun(runtime, 30L * MINUTE_MILLIS);
        assertEquals(1, runtime.status(PLAYER).getSettledTiers());
    }

    @Test
    public void duplicateSettlementUsesTheAuthoritativeTierCount() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        ledger.forcedOutcome = ActivityLedgerPort.Outcome.DUPLICATE;
        ledger.forcedSettledTiers = 2;
        advanceAndRun(runtime, 30L * MINUTE_MILLIS);

        assertEquals(2, runtime.status(PLAYER).getSettledTiers());
    }

    @Test
    public void rejectedNoGuildStopsTracking() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        ledger.forcedOutcome = ActivityLedgerPort.Outcome.REJECTED_NO_GUILD;
        advanceAndRun(runtime, 30L * MINUTE_MILLIS);

        assertFalse(runtime.status(PLAYER).isTracking());
    }

    /** An unknown commit outcome pauses the player and asks for reconciliation instead of retrying. */
    @Test
    public void uncertainSettlementPausesAndNeedsReconciliation() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        ledger.forcedOutcome = ActivityLedgerPort.Outcome.UNCERTAIN;
        advanceAndRun(runtime, 30L * MINUTE_MILLIS);

        assertTrue(runtime.playersNeedingAttention().contains(PLAYER));
        assertEquals(1, notifier.count("reconcile:"));
        // Paused: no further settlement attempts.
        int settlements = ledger.settlements.size();
        advanceAndRun(runtime, 120L * MINUTE_MILLIS);
        assertEquals(settlements, ledger.settlements.size());
    }

    /** A held money reward must not block the guild experience of the same tier. */
    @Test
    public void holdsMoneyButStillCreditsGuildExperience() {
        actions.economyAvailable = false;
        ActivityRuntime runtime = runtime(settingsWithMixedTierRewards());
        guilds.join(PLAYER, GUILD_ID);
        actions.online.add(PLAYER);
        runtime.start();

        advanceAndRun(runtime, 30L * MINUTE_MILLIS);

        assertEquals(50L, ledger.guildExperience);
        assertEquals(1, notifier.count("held:1:"));
        assertTrue(actions.deposits.isEmpty());
        assertEquals(1, ledger.loadPending(PLAYER, runtime.status(PLAYER).getDay()).join().size());
    }

    @Test
    public void paysMoneyWhenTheEconomyIsAvailable() {
        ActivityRuntime runtime = runtime(settingsWithMixedTierRewards());
        guilds.join(PLAYER, GUILD_ID);
        actions.online.add(PLAYER);
        runtime.start();

        advanceAndRun(runtime, 30L * MINUTE_MILLIS);

        assertEquals(Arrays.asList(PLAYER + ":500"), actions.deposits);
        assertEquals(ActivityLedgerPort.RewardStatus.SUCCEEDED, ledger.outcomes.get(0).getStatus());
        assertEquals(0, notifier.count("held:"));
    }

    @Test
    public void statusExposesTheNextTierCountdown() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        advanceAndRun(runtime, 10L * MINUTE_MILLIS);
        ActivityQuery.Status status = runtime.status(PLAYER);
        assertEquals(10L * MINUTE_MILLIS, status.getAccumulatedMillis());
        assertEquals(20L * MINUTE_MILLIS, status.getNextTierMillis());
        assertEquals(4, status.getTiersPerDay());
        assertEquals(30, status.getIntervalMinutes());
    }

    @Test
    public void disableTakesEffectImmediately() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        runtime.reload(ActivitySettings.disabled());

        assertFalse(runtime.isRunning());
        assertFalse(scheduler.isArmed());
        advanceAndRun(runtime, 120L * MINUTE_MILLIS);
        assertTrue(ledger.settlements.isEmpty());
    }

    /** A schedule change only applies from the next settlement day. */
    @Test
    public void scheduleChangeWaitsForTheNextDay() {
        time = new ActivityTestSupport.FakeTime(local(2024, 1, 15, 23, 30));
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        runtime.reload(settings(60, 4, defaultRewardList()));
        assertEquals(30, runtime.getSettings().getIntervalMinutes());

        // Past midnight the new interval is active.
        advanceAndRun(runtime, 31L * MINUTE_MILLIS);
        assertEquals(60, runtime.getSettings().getIntervalMinutes());
    }

    @Test
    public void removesEveryTrackedMemberOfADisbandedGuild() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();
        assertTrue(runtime.status(PLAYER).isTracking());

        runtime.onGuildRemoved(GUILD_ID);

        assertFalse(runtime.status(PLAYER).isTracking());
    }

    @Test
    public void leavingTheGuildStopsTracking() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        guilds.leaveGuild(PLAYER);
        runtime.onGuildMembershipChanged(PLAYER);

        assertFalse(runtime.status(PLAYER).isTracking());
    }

    /** A held reward is executed when the player rejoins after the external condition recovered. */
    @Test
    public void retriesHeldRewardsOnRejoin() {
        actions.economyAvailable = false;
        ActivityRuntime runtime = runtime(settingsWithMixedTierRewards());
        guilds.join(PLAYER, GUILD_ID);
        actions.online.add(PLAYER);
        runtime.start();

        advanceAndRun(runtime, 30L * MINUTE_MILLIS);
        assertTrue(actions.deposits.isEmpty());
        assertEquals(1, notifier.count("held:1:"));

        // The economy recovers and the player rejoins: the pending item is claimed and paid once.
        actions.economyAvailable = true;
        runtime.onPlayerJoin(PLAYER);

        assertEquals(Arrays.asList(PLAYER + ":500"), actions.deposits);
        assertEquals(ActivityLedgerPort.RewardStatus.SUCCEEDED, ledger.outcomes.get(
                ledger.outcomes.size() - 1).getStatus());

        // A second rejoin cannot pay again: the record is no longer pending.
        runtime.onPlayerJoin(PLAYER);
        assertEquals(1, actions.deposits.size());
    }

    /** A retained offline session of an earlier day is dropped instead of resumed. */
    @Test
    public void dropsAStaleOfflineSessionOnQuit() {
        time = new ActivityTestSupport.FakeTime(local(2024, 1, 15, 23, 50));
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();

        advanceAndRun(runtime, 5L * MINUTE_MILLIS);
        // The day turns over while the player is still online; the session becomes stale.
        time.advance(20L * MINUTE_MILLIS);
        guilds.goOffline(PLAYER);
        runtime.onPlayerQuit(PLAYER);

        assertFalse(runtime.status(PLAYER).isTracking());
    }

    /** With only offline sessions retained, exactly one wake-up at the day boundary remains. */
    @Test
    public void keepsASingleDayBoundaryWakeUpForRetainedOfflineSessions() {
        ActivityRuntime runtime = runtime(defaultSettings());
        guilds.join(PLAYER, GUILD_ID);
        runtime.start();
        advanceAndRun(runtime, 5L * MINUTE_MILLIS);

        guilds.goOffline(PLAYER);
        runtime.onPlayerQuit(PLAYER);

        assertTrue(scheduler.isArmed());
        assertTrue(runtime.status(PLAYER).isTracking());
    }

    private ActivityRuntime runtime(ActivitySettings settings) {
        return new ActivityRuntime(settings, scheduler, ledger, guilds,
                new ActivityRewardDispatcher(actions, ledger, DIRECT, null), notifier, DIRECT, time, null);
    }

    /** Advances the fake clock and runs the single armed task, as the server tick would. */
    private void advanceAndRun(ActivityRuntime runtime, long millis) {
        time.advance(millis);
        if (scheduler.isArmed()) {
            scheduler.fire();
        }
    }

    private static long midday() {
        return local(2024, 1, 15, 12, 0);
    }

    private static long local(int year, int month, int day, int hour, int minute) {
        return ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ZONE).toInstant().toEpochMilli();
    }

    private static ActivitySettings defaultSettings() {
        return settings(30, 4, defaultRewardList());
    }

    private static List<Object> defaultRewardList() {
        Map<String, Object> reward = new LinkedHashMap<String, Object>();
        reward.put("type", "GUILD_EXPERIENCE");
        reward.put("gold-equivalent", Long.valueOf(5000L));
        List<Object> rewards = new ArrayList<Object>();
        rewards.add(reward);
        return rewards;
    }

    private static ActivitySettings settings(int intervalMinutes, int tiersPerDay, List<Object> rewards) {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("enabled", Boolean.TRUE);
        root.put("interval-minutes", Integer.valueOf(intervalMinutes));
        root.put("tiers-per-day", Integer.valueOf(tiersPerDay));
        root.put("rewards", rewards);
        return ActivitySettings.fromValues(root, 5000L, 50L);
    }

    private static ActivitySettings settingsWithMixedTierRewards() {
        Map<String, Object> experience = new LinkedHashMap<String, Object>();
        experience.put("type", "GUILD_EXPERIENCE");
        experience.put("gold-equivalent", Long.valueOf(5000L));
        Map<String, Object> money = new LinkedHashMap<String, Object>();
        money.put("type", "MONEY");
        money.put("amount", Long.valueOf(500L));
        List<Object> rewards = new ArrayList<Object>();
        rewards.add(experience);
        rewards.add(money);
        return settings(30, 4, rewards);
    }
}

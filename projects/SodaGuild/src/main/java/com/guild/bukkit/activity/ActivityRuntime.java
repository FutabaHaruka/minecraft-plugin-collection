package com.guild.bukkit.activity;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.logging.Logger;

/**
 * Guild online reward runtime: lifecycle, quota and the single nearest-deadline timer.
 *
 * <p>Design rules taken from the activity charter:
 * <ul>
 *   <li>Online time is counted with a monotonic clock; calendar days are split explicitly with the
 *       configured {@link java.time.ZoneId}, so a wall-clock correction cannot grant extra tiers.</li>
 *   <li>Only members that are online, in a guild, still below their daily cap and not waiting for an
 *       unconfirmed settlement are tracked. Nothing scans all guilds or all players.</li>
 *   <li>One task is armed for the nearest of: a player's next tier, the next day start and the next
 *       periodic checkpoint. With nothing tracked the task is cancelled.</li>
 *   <li>Settlement is committed by the {@link ActivityLedgerPort} first; only then are external
 *       rewards (money, vanilla experience, commands) executed on the primary thread.</li>
 *   <li>All public methods must be called from the primary thread.</li>
 * </ul>
 */
public final class ActivityRuntime implements ActivityQuery {
    /** Upper bound of settlements per timer run; the remainder is drained by the next run. */
    private static final int MAX_SETTLEMENTS_PER_RUN = 32;
    /** Periodic progress checkpoint; a clean quit and the shutdown also save the tail segment. */
    private static final long CHECKPOINT_INTERVAL_MILLIS = 5L * 60L * 1000L;
    /** Delay before a failed progress read is attempted again; never a tight loop. */
    private static final long RETRY_DELAY_MILLIS = 60L * 1000L;
    /** Delay before retrying a guild whose write was busy. */
    private static final long BUSY_RETRY_MILLIS = 2000L;
    private static final long BUSY_RETRY_NANOS = BUSY_RETRY_MILLIS * 1000000L;

    private final GuildOnlineClock clock = new GuildOnlineClock();
    private final ActivityScheduler scheduler;
    private final ActivityLedgerPort ledger;
    private final ActivityGuildLookup guilds;
    private final ActivityRewardDispatcher dispatcher;
    private final ActivityNotifier notifier;
    private final Executor primaryThread;
    private final TimeSource time;
    private final Logger logger;

    /**
     * Read from the database writer through the ledger, so it must be published safely.
     */
    private volatile ActivitySettings settings = ActivitySettings.disabled();
    private volatile ActivitySettings pendingSettings;
    private ActivityScheduler.Handle handle;
    private long nextCheckpointMillis;
    private long nextDayStartMillis;
    private boolean running;

    private final Set<UUID> inFlight = new HashSet<UUID>();
    private final Set<UUID> loading = new HashSet<UUID>();
    private final Set<UUID> limitNotified = new HashSet<UUID>();
    private final Set<UUID> attention = new HashSet<UUID>();
    /** Players whose progress could not be read; retried once per {@link #RETRY_DELAY_MILLIS}. */
    private final Set<UUID> retry = new HashSet<UUID>();
    /** Players whose held rewards are being re-dispatched; prevents a concurrent second pass. */
    private final Set<UUID> pendingRetrying = new HashSet<UUID>();
    /** Earliest monotonic instant a busy guild may be retried. */
    private final java.util.Map<UUID, Long> busyUntilNanos = new java.util.HashMap<>();

    public ActivityRuntime(ActivitySettings settings, ActivityScheduler scheduler, ActivityLedgerPort ledger,
                           ActivityGuildLookup guilds, ActivityRewardDispatcher dispatcher,
                           ActivityNotifier notifier, Executor primaryThread, TimeSource time, Logger logger) {
        if (scheduler == null || ledger == null || guilds == null || dispatcher == null
                || primaryThread == null || time == null) {
            throw new NullPointerException("scheduler, ledger, guilds, dispatcher, primaryThread and time are required");
        }
        this.settings = settings == null ? ActivitySettings.disabled() : settings;
        this.scheduler = scheduler;
        this.ledger = ledger;
        this.guilds = guilds;
        this.dispatcher = dispatcher;
        this.notifier = notifier == null ? ActivityNotifier.NONE : notifier;
        this.primaryThread = primaryThread;
        this.time = time;
        this.logger = logger;
    }

    /** The system clock; online time stays monotonic while days follow the wall clock. */
    public static final TimeSource SYSTEM_TIME = new TimeSource() {
        @Override public long nanoTime() {
            return System.nanoTime();
        }

        @Override public long currentTimeMillis() {
            return System.currentTimeMillis();
        }
    };

    public ActivitySettings getSettings() {
        return settings;
    }

    /** True while the runtime is armed and accepting time. */
    public boolean isRunning() {
        return running;
    }

    /** Starts the module and adopts the members that are already online once. */
    public void start() {
        if (running) {
            return;
        }
        if (!settings.isEnabled()) {
            info("公会在线奖励未启用。");
            return;
        }
        if (!ledger.isAvailable()) {
            warn("公会在线奖励已停用：" + ledger.unavailabilityReason());
            return;
        }
        running = true;
        long nowMillis = time.currentTimeMillis();
        nextCheckpointMillis = nowMillis + CHECKPOINT_INTERVAL_MILLIS;
        nextDayStartMillis = settings.nextDayStartMillis(nowMillis);
        adoptOnlinePlayers();
        arm();
        info("公会在线奖励已启动，间隔 " + settings.getIntervalMinutes() + " 分钟，每日 "
                + settings.getTiersPerDay() + " 档，时区 " + settings.getZone().getId() + "。");
    }

    /** Applies a newly parsed configuration. A rejected parse must never reach this method. */
    public void reload(ActivitySettings next) {
        if (next == null) {
            return;
        }
        if (!next.isEnabled()) {
            settings = next;
            pendingSettings = null;
            if (!running) {
                return;
            }
            // Save the tail before counting stops; already credited rewards are untouched.
            checkpointNow();
            cancel();
            for (UUID playerId : clock.trackedPlayers()) {
                clock.pause(playerId, time.nanoTime());
            }
            running = false;
            info("公会在线奖励已停用，已入账奖励保留。");
            return;
        }
        if (!running) {
            // Either the first enable or a retry after a failed start: both go through start(), so an
            // unavailable ledger still keeps the module off instead of silently running without it.
            settings = next;
            pendingSettings = null;
            start();
            return;
        }
        if (settings.getSignature().equals(next.getSignature())) {
            // Back to the active configuration: nothing may stay queued for the next day.
            settings = next;
            pendingSettings = null;
            arm();
            return;
        }
        pendingSettings = next;
        info("公会在线奖励配置已更改，间隔、档数、奖项与时区从下一结算日生效。");
        arm();
    }

    public void onPlayerJoin(UUID playerId) {
        if (!running || playerId == null) {
            return;
        }
        GuildOnlineClock.Tracked tracked = clock.state(playerId);
        if (tracked != null && attention.contains(playerId)
                && tracked.getDay().equals(settings.dayOf(time.currentTimeMillis()))) {
            retryHeldRewards(playerId);
            return;
        }
        if (tracked != null) {
            long guildId = guilds.guildOf(playerId);
            boolean sameDay = tracked.getDay() != null
                    && tracked.getDay().equals(settings.dayOf(time.currentTimeMillis()));
            // A same-guild rejoin on the same day continues the valid time. A rejoin on a later day
            // must reload today's state instead of resuming yesterday's progress.
            if (sameDay && guildId != 0L && guildId == tracked.getGuildId()
                    && tracked.getSettledTiers() < settings.getTiersPerDay()) {
                clock.resume(playerId, time.nanoTime());
                retryHeldRewards(playerId);
                arm();
                return;
            }
        }
        clock.untrack(playerId);
        beginTracking(playerId);
        retryHeldRewards(playerId);
    }

    public void onPlayerQuit(UUID playerId) {
        if (!running || playerId == null) {
            return;
        }
        GuildOnlineClock.Tracked tracked = clock.state(playerId);
        if (tracked == null) {
            return;
        }
        clock.pause(playerId, time.nanoTime());
        checkpointOf(playerId);
        // A session from an earlier day has nothing valid left to keep; a same-day one is retained
        // so a rejoin of the same guild continues it.
        if (tracked.getDay() == null
                || !tracked.getDay().equals(settings.dayOf(time.currentTimeMillis()))) {
            clock.untrack(playerId);
        }
        arm();
    }

    /**
     * Called after any commit that may have changed the player's guild. A same-guild rejoin keeps
     * the valid time; a guild change drops the un-settled time and keeps the settled tier count.
     */
    public void onGuildMembershipChanged(UUID playerId) {
        if (!running || playerId == null) {
            return;
        }
        long guildId = guilds.guildOf(playerId);
        if (guildId == 0L) {
            clock.untrack(playerId);
            retry.remove(playerId);
            return;
        }
        GuildOnlineClock.Tracked tracked = clock.state(playerId);
        if (tracked != null && tracked.getGuildId() == guildId) {
            arm();
            return;
        }
        clock.untrack(playerId);
        beginTracking(playerId);
        arm();
    }

    /** Drops every tracked member of a disbanded or deleted guild. */
    public void onGuildRemoved(long guildId) {
        if (!running || guildId == 0L) {
            return;
        }
        for (UUID playerId : clock.trackedPlayers()) {
            GuildOnlineClock.Tracked tracked = clock.state(playerId);
            if (tracked != null && tracked.getGuildId() == guildId) {
                clock.untrack(playerId);
                inFlight.remove(playerId);
                loading.remove(playerId);
            }
        }
        arm();
    }

    /** Persists the current progress of every tracked player. */
    public void checkpointNow() {
        if (clock.size() == 0) {
            return;
        }
        long nowNanos = time.nanoTime();
        List<ActivityLedgerPort.Progress> progress = new ArrayList<ActivityLedgerPort.Progress>(clock.size());
        for (UUID playerId : clock.trackedPlayers()) {
            GuildOnlineClock.Tracked tracked = clock.state(playerId);
            if (tracked == null) {
                continue;
            }
            long accumulatedMillis = clock.fold(playerId, nowNanos);
            progress.add(new ActivityLedgerPort.Progress(playerId, tracked.getGuildId(), tracked.getDay(),
                    tracked.getSettledTiers(), accumulatedMillis));
        }
        writeCheckpoint(progress);
    }

    /**
     * Retries the players whose progress read failed. Each attempt removes the entry first, so a
     * repeated failure re-adds it and the next attempt happens one {@link #RETRY_DELAY_MILLIS} later.
     */
    private void retryPlayers() {
        if (retry.isEmpty()) {
            return;
        }
        List<UUID> pending = new ArrayList<UUID>(retry);
        retry.clear();
        for (UUID playerId : pending) {
            if (clock.isTracking(playerId) || inFlight.contains(playerId)) {
                continue;
            }
            beginTracking(playerId);
        }
    }

    /** Stops counting, saves the tail segment and releases the timer. */
    public void stop() {
        if (!running) {
            return;
        }
        running = false;
        cancel();
        checkpointNow();
        clock.clear();
        inFlight.clear();
        loading.clear();
        limitNotified.clear();
        attention.clear();
        retry.clear();
    }

    @Override
    public ActivityQuery.Status status(UUID playerId) {
        if (!settings.isEnabled()) {
            return ActivityQuery.Status.disabled();
        }
        GuildOnlineClock.Tracked tracked = playerId == null ? null : clock.state(playerId);
        if (tracked == null) {
            return new ActivityQuery.Status(true, false, 0L, null, 0, settings.getTiersPerDay(), 0L, -1L,
                    false, settings.getIntervalMinutes());
        }
        long nowNanos = time.nanoTime();
        long accumulatedMillis = clock.accumulatedMillis(playerId, nowNanos);
        long remaining = clock.remainingMillis(playerId, settings.getIntervalNanos(), nowNanos);
        boolean limitReached = tracked.getSettledTiers() >= settings.getTiersPerDay();
        return new ActivityQuery.Status(true, true, tracked.getGuildId(), tracked.getDay(),
                tracked.getSettledTiers(), settings.getTiersPerDay(), accumulatedMillis,
                remaining == Long.MAX_VALUE ? -1L : remaining, limitReached, settings.getIntervalMinutes());
    }

    @Override
    public CompletableFuture<ActivityLedgerPort.DayReport> report(UUID playerId) {
        if (playerId == null || !ledger.isAvailable()) {
            return CompletableFuture.completedFuture(ActivityLedgerPort.DayReport.empty());
        }
        LocalDate day = settings.dayOf(time.currentTimeMillis());
        return ledger.report(playerId, day);
    }

    private void adoptOnlinePlayers() {
        for (UUID playerId : guilds.onlinePlayers()) {
            if (playerId != null && guilds.guildOf(playerId) != 0L) {
                beginTracking(playerId);
            }
        }
    }

    private void beginTracking(final UUID playerId) {
        if (!running || !settings.isEnabled()) {
            return;
        }
        final long guildId = guilds.guildOf(playerId);
        if (guildId == 0L || !guilds.isOnline(playerId)) {
            // A member added while offline (or a player without a guild) never starts the clock.
            clock.untrack(playerId);
            retry.remove(playerId);
            return;
        }
        if (loading.contains(playerId) || inFlight.contains(playerId)) {
            return;
        }
        final LocalDate day = settings.dayOf(time.currentTimeMillis());
        final long trackingStartNanos = time.nanoTime();
        loading.add(playerId);
        try {
            ledger.loadDay(playerId, day).whenComplete((state, failure) ->
                    primaryThread.execute(() -> applyLoaded(playerId, guildId, day, trackingStartNanos, state, failure)));
        } catch (RuntimeException failure) {
            loading.remove(playerId);
            retry.add(playerId);
            warn("无法提交公会在线奖励进度读取，稍后重试：" + describe(failure));
        }
    }

    private void applyLoaded(UUID playerId, long expectedGuild, LocalDate day, long trackingStartNanos,
                             ActivityLedgerPort.DayState state, Throwable failure) {
        loading.remove(playerId);
        if (!running || !settings.isEnabled()) {
            return;
        }
        if (failure != null) {
            clock.untrack(playerId);
            // Retried on a later run instead of spinning; the player simply does not accrue until then.
            retry.add(playerId);
            warn("无法读取公会在线奖励进度，稍后重试：" + describe(failure));
            arm();
            return;
        }
        long currentGuild = guilds.guildOf(playerId);
        if (currentGuild == 0L || currentGuild != expectedGuild || !guilds.isOnline(playerId)) {
            // The membership or the online state changed while loading; the hooks re-run this path.
            arm();
            return;
        }
        ActivityLedgerPort.DayState loaded = state == null ? ActivityLedgerPort.DayState.empty() : state;
        retry.remove(playerId);
        int settledTiers = loaded.getSettledTiers();
        // The stored partial time only continues for the same guild; a guild change drops it.
        long accumulatedMillis = loaded.getGuildId() == expectedGuild ? loaded.getAccumulatedMillis() : 0L;
        long nowNanos = time.nanoTime();
        clock.track(playerId, expectedGuild, day, settledTiers, accumulatedMillis, nowNanos);
        if (settledTiers >= settings.getTiersPerDay()) {
            clock.pause(playerId, nowNanos);
            notifyLimit(playerId, settings.getTiersPerDay());
        }
        retryHeldRewards(playerId);
        arm();
    }

    private void settleDue(long nowNanos) {
        if (!settings.isEnabled()) {
            return;
        }
        int tiersPerDay = settings.getTiersPerDay();
        long intervalNanos = settings.getIntervalNanos();
        List<UUID> due = clock.takeDue(intervalNanos, nowNanos, MAX_SETTLEMENTS_PER_RUN);
        for (UUID playerId : due) {
            if (inFlight.contains(playerId) || loading.contains(playerId)) {
                continue;
            }
            if (isBackingOff(playerId, nowNanos)) {
                continue;
            }
            GuildOnlineClock.Tracked tracked = clock.state(playerId);
            if (tracked == null) {
                continue;
            }
            if (tracked.getSettledTiers() >= tiersPerDay) {
                clock.pause(playerId, nowNanos);
                notifyLimit(playerId, tiersPerDay);
                continue;
            }
            settle(playerId, tracked, nowNanos);
        }
    }

    private void settle(UUID playerId, GuildOnlineClock.Tracked tracked, long nowNanos) {
        final int tier = tracked.getSettledTiers() + 1;
        List<ActivitySettings.Reward> rewards = settings.rewardsForTier(tier);
        if (rewards.isEmpty()) {
            clock.pause(playerId, nowNanos);
            warn("公会在线奖励第 " + tier + " 档没有可用奖励，已暂停该玩家的计时。");
            return;
        }
        // The real online time of the day, including the un-settled remainder, so the ledger can
        // persist the progress and settle the tier in one transaction.
        long unsettledMillis = clock.accumulatedMillis(playerId, nowNanos);
        final long expectedGuild = tracked.getGuildId();
        final LocalDate expectedDay = tracked.getDay();
        inFlight.add(playerId);
        final ActivityLedgerPort.Settlement settlement = new ActivityLedgerPort.Settlement(
                playerId, expectedGuild, expectedDay, tier, unsettledMillis, rewards);
        try {
            ledger.settle(settlement).whenComplete((result, failure) -> primaryThread.execute(
                    () -> onSettled(playerId, tier, expectedGuild, expectedDay, result, failure)));
        } catch (RuntimeException failure) {
            inFlight.remove(playerId);
            if (isBusy(failure)) {
                // A concurrent write for the same guild: keep the time and retry shortly.
                backOff(playerId, nowNanos);
            } else {
                clock.pause(playerId, nowNanos);
                attention.add(playerId);
                warn("提交公会在线奖励第 " + tier + " 档失败，已暂停该玩家计时：" + describe(failure));
            }
        }
    }

    private void onSettled(UUID playerId, int tier, long expectedGuild, LocalDate expectedDay,
                           ActivityLedgerPort.SettlementResult result, Throwable failure) {
        inFlight.remove(playerId);
        if (!running) {
            return;
        }
        long nowNanos = time.nanoTime();
        boolean sameContext = matchesContext(playerId, expectedGuild, expectedDay);
        if (failure != null) {
            if (isBusy(failure)) {
                if (sameContext) backOff(playerId, nowNanos);
                arm();
                return;
            }
            if (sameContext) {
                clock.pause(playerId, nowNanos);
                attention.add(playerId);
            }
            warn("公会在线奖励第 " + tier + " 档结算失败：" + describe(failure));
            notifier.onRewardsNeedingReconciliation(playerId, "结算失败");
            arm();
            return;
        }
        if (result == null) {
            if (sameContext) {
                clock.pause(playerId, nowNanos);
                attention.add(playerId);
            }
            warn("公会在线奖励第 " + tier + " 档结算没有返回结果。");
            notifier.onRewardsNeedingReconciliation(playerId, "结算无结果");
            arm();
            return;
        }
        switch (result.getOutcome()) {
            case SETTLED:
            case DUPLICATE:
                if (sameContext) {
                    clock.consumeTier(playerId, settings.getIntervalNanos(), nowNanos);
                    clock.setSettledTiers(playerId, result.getSettledTiers());
                    busyUntilNanos.remove(playerId);
                }
                notifier.onTierSettled(playerId, tier, settings.getTiersPerDay(), descriptions(tier));
                dispatchPending(playerId, result.getPending());
                if (sameContext && result.getSettledTiers() >= settings.getTiersPerDay()) {
                    clock.pause(playerId, nowNanos);
                    notifyLimit(playerId, settings.getTiersPerDay());
                }
                break;
            case REJECTED_BUSY:
                // Nothing was written; the accumulated time is untouched, so retry shortly.
                backOff(playerId, nowNanos);
                break;
            case REJECTED_CAP:
                if (sameContext) {
                    clock.setSettledTiers(playerId, result.getSettledTiers());
                    clock.pause(playerId, nowNanos);
                }
                notifyLimit(playerId, settings.getTiersPerDay());
                break;
            case REJECTED_NO_GUILD:
                if (sameContext) {
                    clock.untrack(playerId);
                }
                break;
            case REJECTED_CONFLICT:
                if (sameContext) {
                    clock.setSettledTiers(playerId, result.getSettledTiers());
                    clock.pause(playerId, nowNanos);
                }
                attention.add(playerId);
                warn("公会在线奖励第 " + tier + " 档因并发变更被拒绝，已暂停该玩家计时："
                        + result.getDetail());
                notifier.onRewardsNeedingReconciliation(playerId, "并发变更");
                break;
            default:
                if (sameContext) {
                    clock.pause(playerId, nowNanos);
                }
                attention.add(playerId);
                warn("公会在线奖励第 " + tier + " 档提交结果待核对，已暂停该玩家计时，请勿重复发放："
                        + result.getDetail());
                notifier.onRewardsNeedingReconciliation(playerId, "结果待核对");
                break;
        }
        arm();
    }

    /** True when the tracked entry still describes the settlement that just completed. */
    private boolean matchesContext(UUID playerId, long expectedGuild, LocalDate expectedDay) {
        GuildOnlineClock.Tracked tracked = clock.state(playerId);
        if (tracked == null || tracked.getGuildId() != expectedGuild) {
            return false;
        }
        return expectedDay != null && expectedDay.equals(tracked.getDay());
    }

    /** Schedules a short retry for a guild whose write was busy. */
    private void backOff(UUID playerId, long nowNanos) {
        busyUntilNanos.put(playerId, nowNanos + BUSY_RETRY_NANOS);
    }

    private static boolean isBusy(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ActivityBusyException) {
                return true;
            }
        }
        return false;
    }

    /** True while this player must not be settled again yet. */
    private boolean isBackingOff(UUID playerId, long nowNanos) {
        Long until = busyUntilNanos.get(playerId);
        return until != null && nowNanos < until.longValue();
    }

    private void dispatchPending(final UUID playerId, List<ActivityLedgerPort.PendingReward> pending) {
        if (pending == null || pending.isEmpty()) {
            return;
        }
        final int requested = pending.size();
        try {
            dispatcher.dispatch(playerId, pending).whenComplete((report, failure) ->
                    primaryThread.execute(() -> onDispatchComplete(playerId, requested, report, failure)));
        } catch (RuntimeException failure) {
            warn("公会在线奖励外发失败，奖励项保留待发：" + describe(failure));
            notifier.onRewardsHeld(playerId, requested, "外发异常");
        }
    }

    private void onDispatchComplete(UUID playerId, int requested, ActivityRewardDispatcher.Report report,
                                    Throwable failure) {
        if (!running) {
            return;
        }
        if (failure != null || report == null) {
            warn("公会在线奖励外发失败，奖励项保留待发：" + describe(failure));
            notifier.onRewardsHeld(playerId, requested, "外发异常");
            return;
        }
        if (report.getPending() > 0) {
            notifier.onRewardsHeld(playerId, report.getPending(), report.getHoldReason());
        }
        if (report.getNeedsReconciliation() > 0) {
            warn("公会在线奖励外发结果待核对：" + report.getReconciliationDetail());
            notifier.onRewardsNeedingReconciliation(playerId, report.getReconciliationDetail());
        }
    }

    /**
     * Retries the items of today that are still pending, once per join or startup adoption. Each item
     * is claimed before it is executed, so a concurrent or repeated pass cannot pay twice.
     */
    private void retryHeldRewards(final UUID playerId) {
        if (!running || !settings.isEnabled() || !guilds.isOnline(playerId)) {
            return;
        }
        if (!pendingRetrying.add(playerId)) {
            return;
        }
        final LocalDate day = settings.dayOf(time.currentTimeMillis());
        try {
            ledger.loadPending(playerId, day).whenComplete((pending, failure) ->
                    primaryThread.execute(() -> {
                        pendingRetrying.remove(playerId);
                        if (!running || failure != null || pending == null || pending.isEmpty()) {
                            return;
                        }
                        dispatchPending(playerId, pending);
                    }));
        } catch (RuntimeException failure) {
            pendingRetrying.remove(playerId);
            warn("无法读取待发的公会在线奖励：" + describe(failure));
        }
    }

    private List<String> descriptions(int tier) {
        List<String> descriptions = new ArrayList<String>();
        for (ActivitySettings.Reward reward : settings.rewardsForTier(tier)) {
            descriptions.add(reward.describe());
        }
        return Collections.unmodifiableList(descriptions);
    }

    private void notifyLimit(UUID playerId, int tiersPerDay) {
        if (limitNotified.add(playerId)) {
            notifier.onDailyLimitReached(playerId, tiersPerDay);
        }
    }

    private void checkpointOf(UUID playerId) {
        GuildOnlineClock.Tracked tracked = clock.state(playerId);
        if (tracked == null) {
            return;
        }
        long accumulatedMillis = clock.fold(playerId, time.nanoTime());
        writeCheckpoint(Collections.singletonList(new ActivityLedgerPort.Progress(playerId,
                tracked.getGuildId(), tracked.getDay(), tracked.getSettledTiers(), accumulatedMillis)));
    }

    private void writeCheckpoint(List<ActivityLedgerPort.Progress> progress) {
        if (progress.isEmpty()) {
            return;
        }
        try {
            ledger.checkpoint(progress).whenComplete((ignored, failure) -> {
                if (failure != null) {
                    warn("保存公会在线奖励进度失败：" + describe(failure));
                }
            });
        } catch (RuntimeException failure) {
            warn("无法提交公会在线奖励进度：" + describe(failure));
        }
    }

    private void run() {
        handle = null;
        if (!running) {
            return;
        }
        long nowNanos = time.nanoTime();
        long nowMillis = time.currentTimeMillis();
        try {
            if (nowMillis >= nextDayStartMillis) {
                // Settle what completed before midnight against the old day, then split at midnight.
                long pastMidnightMillis = nowMillis - nextDayStartMillis;
                long midnightNanos = nowNanos - pastMidnightMillis * 1000000L;
                settleDue(midnightNanos);
                rollDay(nowMillis, midnightNanos, nowNanos);
            }
            if (nowMillis >= nextCheckpointMillis) {
                checkpointNow();
                nextCheckpointMillis = nowMillis + CHECKPOINT_INTERVAL_MILLIS;
            }
            retryPlayers();
            settleDue(nowNanos);
        } catch (RuntimeException failure) {
            warn("公会在线奖励调度异常：" + describe(failure));
        } finally {
            arm();
        }
    }

    /**
     * Moves every tracked entry to the new day: partial progress and the daily quota restart, and a
     * configuration that was waiting for the next settlement day becomes active.
     */
    private void rollDay(long nowMillis, long midnightNanos, long nowNanos) {
        LocalDate day = settings.dayOf(nowMillis);
        clock.rollDay(day, midnightNanos, nowNanos);
        Set<UUID> online = new HashSet<UUID>(guilds.onlinePlayers());
        for (UUID playerId : clock.trackedPlayers()) {
            GuildOnlineClock.Tracked tracked = clock.state(playerId);
            if (tracked == null || tracked.isRunning()) {
                continue;
            }
            if (online.contains(playerId)) {
                clock.resume(playerId, nowNanos);
            } else {
                clock.untrack(playerId);
            }
        }
        limitNotified.clear();
        attention.clear();
        // Safety net for a membership change whose hook was missed: adopt online members that are
        // not tracked yet. This walks the online set only, once per day.
        for (UUID playerId : online) {
            if (!clock.isTracking(playerId) && guilds.guildOf(playerId) != 0L) {
                beginTracking(playerId);
            }
        }
        if (pendingSettings != null) {
            settings = pendingSettings;
            pendingSettings = null;
            info("公会在线奖励的新配置已从新的结算日生效。");
        }
        nextDayStartMillis = settings.nextDayStartMillis(nowMillis);
    }

    /** Arms the single task for the nearest deadline, or cancels it when nothing is tracked. */
    private void arm() {
        cancel();
        if (!running || !settings.isEnabled()) {
            return;
        }
        if (retry.isEmpty() && !hasRunningEntry()) {
            if (clock.size() == 0) {
                // Nothing tracked and nothing to retry: no task at all.
                return;
            }
            // Only retained offline sessions remain. One wake-up at the day boundary prunes them,
            // which is far cheaper than a periodic checkpoint with nothing to save.
            long delay = Math.max(0L, nextDayStartMillis - time.currentTimeMillis());
            handle = scheduler.schedule(delay, this::run);
            return;
        }
        long nowNanos = time.nanoTime();
        long nowMillis = time.currentTimeMillis();
        long nearestMillis = Math.min(nextCheckpointMillis, nextDayStartMillis);
        if (!retry.isEmpty()) {
            nearestMillis = Math.min(nearestMillis, nowMillis + RETRY_DELAY_MILLIS);
        }
        long intervalNanos = settings.getIntervalNanos();
        for (UUID playerId : clock.trackedPlayers()) {
            if (inFlight.contains(playerId)) {
                continue;
            }
            Long busyUntil = busyUntilNanos.get(playerId);
            if (busyUntil != null) {
                long busyDelay = Math.max(0L, busyUntil.longValue() - nowNanos);
                long absolute = nowMillis + (busyDelay + 999999L) / 1000000L;
                if (absolute < nearestMillis) {
                    nearestMillis = absolute;
                }
                continue;
            }
            long remaining = clock.remainingMillis(playerId, intervalNanos, nowNanos);
            if (remaining == Long.MAX_VALUE) {
                continue;
            }
            long absolute = nowMillis + remaining;
            if (absolute < nearestMillis) {
                nearestMillis = absolute;
            }
        }
        long delay = Math.max(0L, nearestMillis - nowMillis);
        try {
            handle = scheduler.schedule(delay, this::run);
        } catch (RuntimeException failure) {
            handle = null;
            warn("无法调度公会在线奖励任务：" + describe(failure));
        }
    }

    private void cancel() {
        if (handle != null) {
            handle.cancel();
            handle = null;
        }
    }

    /** True when at least one tracked entry is currently counting time. */
    private boolean hasRunningEntry() {
        for (UUID playerId : clock.trackedPlayers()) {
            GuildOnlineClock.Tracked tracked = clock.state(playerId);
            if (tracked != null && tracked.isRunning()) {
                return true;
            }
        }
        return false;
    }

    private void info(String message) {
        if (logger != null) {
            logger.info(message);
        }
    }

    private void warn(String message) {
        if (logger != null) {
            logger.warning(message);
        }
    }

    private static String describe(Throwable failure) {
        if (failure == null) {
            return "未知错误";
        }
        String message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null ? "" : "(" + message + ")");
    }

    /** Tiers that still wait for an administrator, for the admin reconciliation page. */
    public Set<UUID> playersNeedingAttention() {
        return Collections.unmodifiableSet(new LinkedHashSet<UUID>(attention));
    }
}

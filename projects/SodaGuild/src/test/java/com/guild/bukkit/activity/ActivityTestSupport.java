package com.guild.bukkit.activity;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Shared fakes so the activity rules are testable without a Bukkit server. */
final class ActivityTestSupport {
    private ActivityTestSupport() {
    }

    /** A scheduler that records the single armed task and runs it on demand. */
    static final class FakeScheduler implements ActivityScheduler {
        private Runnable task;
        private long delayMillis = -1L;
        private Handle owner;
        private int schedules;
        private int cancels;

        @Override
        public Handle schedule(long delayMillis, Runnable task) {
            this.task = task;
            this.delayMillis = delayMillis;
            this.schedules++;
            FakeHandle handle = new FakeHandle();
            this.owner = handle;
            return handle;
        }

        private final class FakeHandle implements Handle {
            @Override
            public void cancel() {
                cancels++;
                if (owner == this) {
                    task = null;
                }
            }
        }

        boolean isArmed() {
            return task != null;
        }

        long delayMillis() {
            return delayMillis;
        }

        int schedules() {
            return schedules;
        }

        int cancels() {
            return cancels;
        }

        /** Runs the armed task once; the task normally arms the next one. */
        void fire() {
            Runnable armed = task;
            task = null;
            if (armed != null) {
                armed.run();
            }
        }
    }

    /** A manually advanced clock; nanos and millis advance together. */
    static final class FakeTime implements TimeSource {
        private long millis;
        private long nanos;

        FakeTime(long startMillis) {
            this.millis = startMillis;
            this.nanos = startMillis * 1000000L;
        }

        @Override
        public long nanoTime() {
            return nanos;
        }

        @Override
        public long currentTimeMillis() {
            return millis;
        }

        void advance(long millis) {
            this.millis += millis;
            this.nanos += millis * 1000000L;
        }
    }

    /** Guild membership and online set used by the runtime. */
    static final class FakeGuildLookup implements ActivityGuildLookup {
        private final Map<UUID, Long> guilds = new LinkedHashMap<UUID, Long>();
        private final Set<UUID> online = new LinkedHashSet<UUID>();

        void put(UUID playerId, long guildId) {
            guilds.put(playerId, Long.valueOf(guildId));
        }

        void join(UUID playerId, long guildId) {
            guilds.put(playerId, Long.valueOf(guildId));
            online.add(playerId);
        }

        void leaveGuild(UUID playerId) {
            guilds.remove(playerId);
        }

        void goOffline(UUID playerId) {
            online.remove(playerId);
        }

        void goOnline(UUID playerId) {
            online.add(playerId);
        }

        @Override
        public long guildOf(UUID playerId) {
            Long guildId = guilds.get(playerId);
            return guildId == null ? 0L : guildId.longValue();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online.contains(playerId);
        }

        @Override
        public Collection<UUID> onlinePlayers() {
            return new ArrayList<UUID>(online);
        }
    }

    /** External actions with switchable availability and recorded calls. */
    static class FakeActions implements ActivityExternalActions {
        boolean economyAvailable = true;
        boolean depositResult = true;
        boolean operatorAvailable = true;
        RuntimeException depositFailure;
        RuntimeException experienceFailure;
        RuntimeException consoleFailure;
        RuntimeException operatorFailure;
        final Set<UUID> online = new LinkedHashSet<UUID>();
        final List<String> deposits = new ArrayList<String>();
        final List<String> experienceGrants = new ArrayList<String>();
        final List<String> consoleCommands = new ArrayList<String>();
        final List<String> operatorCommands = new ArrayList<String>();

        @Override
        public boolean economyAvailable() {
            return economyAvailable;
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online.contains(playerId);
        }

        @Override
        public String playerName(UUID playerId) {
            return "player-" + playerId.toString().substring(0, 8);
        }

        @Override
        public boolean depositMoney(UUID playerId, long amount) {
            if (depositFailure != null) {
                throw depositFailure;
            }
            deposits.add(playerId + ":" + amount);
            return depositResult;
        }

        @Override
        public void givePlayerExperience(UUID playerId, int amount) {
            if (experienceFailure != null) {
                throw experienceFailure;
            }
            experienceGrants.add(playerId + ":" + amount);
        }

        @Override
        public boolean runConsoleCommand(String command) {
            if (consoleFailure != null) {
                throw consoleFailure;
            }
            consoleCommands.add(command);
            return true;
        }

        @Override
        public boolean canRunOperatorCommand(UUID account) {
            return operatorAvailable;
        }

        @Override
        public boolean runOperatorCommand(UUID account, String command) {
            if (operatorFailure != null) {
                throw operatorFailure;
            }
            operatorCommands.add(account + ":" + command);
            return true;
        }
    }

    /** In-memory ledger that mimics the documented transactional semantics. */
    static final class FakeLedger implements ActivityLedgerPort {
        private final Map<String, Stored> stored = new LinkedHashMap<String, Stored>();
        private final Set<String> uniqueKeys = new LinkedHashSet<String>();
        private final Map<String, Record> records = new LinkedHashMap<String, Record>();
        final List<Settlement> settlements = new ArrayList<Settlement>();
        final List<Progress> checkpoints = new ArrayList<Progress>();
        final List<RewardOutcome> outcomes = new ArrayList<RewardOutcome>();
        final List<DayReport> reports = new ArrayList<DayReport>();
        boolean available = true;
        String reason = "";
        Outcome forcedOutcome;
        int forcedSettledTiers = -1;
        int failLoadsRemaining;
        long guildExperience;
        long settlementIntervalMillis = 30L * 60L * 1000L;

        @Override
        public boolean isAvailable() {
            return available;
        }

        @Override
        public String unavailabilityReason() {
            return reason;
        }

        @Override
        public CompletableFuture<DayState> loadDay(UUID playerId, LocalDate day) {
            if (failLoadsRemaining > 0) {
                failLoadsRemaining--;
                CompletableFuture<DayState> failed = new CompletableFuture<DayState>();
                failed.completeExceptionally(new IllegalStateException("load failed"));
                return failed;
            }
            Stored value = stored.get(key(playerId, day));
            if (value == null) {
                return CompletableFuture.completedFuture(DayState.empty());
            }
            return CompletableFuture.completedFuture(new DayState(value.guildId, value.settledTiers,
                    value.accumulatedMillis));
        }

        @Override
        public CompletableFuture<SettlementResult> settle(Settlement settlement) {
            settlements.add(settlement);
            String key = key(settlement.getPlayerId(), settlement.getDay());
            Stored value = stored.get(key);
            if (value == null) {
                value = new Stored(settlement.getGuildId());
                stored.put(key, value);
            }
            if (forcedOutcome != null) {
                int reported = forcedSettledTiers >= 0 ? forcedSettledTiers : value.settledTiers;
                return CompletableFuture.completedFuture(
                        new SettlementResult(forcedOutcome, reported, null, "forced"));
            }
            String uniqueKey = key + "#" + settlement.getTier();
            if (!uniqueKeys.add(uniqueKey)) {
                return CompletableFuture.completedFuture(new SettlementResult(Outcome.DUPLICATE,
                        value.settledTiers, null, "duplicate"));
            }
            value.guildId = settlement.getGuildId();
            value.settledTiers = Math.max(value.settledTiers, settlement.getTier());
            value.accumulatedMillis = Math.max(0L,
                    settlement.getUnsettledMillis() - settlementIntervalMillis);
            List<PendingReward> pending = new ArrayList<PendingReward>();
            for (ActivitySettings.Reward reward : settlement.getRewards()) {
                if (reward.getType() == ActivitySettings.RewardType.GUILD_EXPERIENCE) {
                    guildExperience += reward.getAmount();
                    continue;
                }
                PendingReward item = new PendingReward(uniqueKey + "/" + reward.getId(),
                        settlement.getPlayerId(), settlement.getGuildId(), settlement.getDay(),
                        settlement.getTier(), reward);
                records.put(item.getRecordId(), new Record(item));
                pending.add(item);
            }
            return CompletableFuture.completedFuture(new SettlementResult(Outcome.SETTLED,
                    value.settledTiers, pending, ""));
        }

        @Override
        public CompletableFuture<Boolean> claim(String recordId) {
            Record record = records.get(recordId);
            if (record == null) {
                return CompletableFuture.completedFuture(Boolean.FALSE);
            }
            // Compare-and-set: only the first claim wins.
            if (record.status != RewardStatus.PENDING) {
                return CompletableFuture.completedFuture(Boolean.FALSE);
            }
            record.status = RewardStatus.RUNNING;
            return CompletableFuture.completedFuture(Boolean.TRUE);
        }

        @Override
        public CompletableFuture<List<PendingReward>> loadPending(UUID playerId, LocalDate day) {
            List<PendingReward> pending = new ArrayList<PendingReward>();
            for (Record record : records.values()) {
                if (record.status != RewardStatus.PENDING) {
                    continue;
                }
                if (!record.item.getPlayerId().equals(playerId) || !record.item.getDay().equals(day)) {
                    continue;
                }
                pending.add(record.item);
            }
            return CompletableFuture.completedFuture(pending);
        }

        @Override
        public CompletableFuture<Void> checkpoint(List<Progress> progress) {
            checkpoints.addAll(progress);
            for (Progress entry : progress) {
                Stored value = stored.get(key(entry.getPlayerId(), entry.getDay()));
                if (value == null) {
                    value = new Stored(entry.getGuildId());
                    stored.put(key(entry.getPlayerId(), entry.getDay()), value);
                }
                value.guildId = entry.getGuildId();
                value.settledTiers = entry.getSettledTiers();
                value.accumulatedMillis = entry.getAccumulatedMillis();
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<DayReport> report(UUID playerId, LocalDate day) {
            Stored value = stored.get(key(playerId, day));
            if (value == null) {
                return CompletableFuture.completedFuture(DayReport.empty());
            }
            DayReport report = new DayReport(value.settledTiers, value.accumulatedMillis,
                    new ArrayList<RewardLine>());
            reports.add(report);
            return CompletableFuture.completedFuture(report);
        }

        @Override
        public CompletableFuture<Void> recordRewardOutcome(RewardOutcome outcome) {
            outcomes.add(outcome);
            Record record = records.get(outcome.getRecordId());
            if (record != null) {
                record.status = outcome.getStatus();
            }
            return CompletableFuture.completedFuture(null);
        }

        /** Current stored status of one record, or {@code null} when it does not exist. */
        RewardStatus statusOf(String recordId) {
            Record record = records.get(recordId);
            return record == null ? null : record.status;
        }

        private static final class Record {
            private final PendingReward item;
            private RewardStatus status = RewardStatus.PENDING;

            private Record(PendingReward item) {
                this.item = item;
            }
        }

        private static String key(UUID playerId, LocalDate day) {
            return playerId + "@" + day;
        }

        private static final class Stored {
            private long guildId;
            private int settledTiers;
            private long accumulatedMillis;

            private Stored(long guildId) {
                this.guildId = guildId;
            }
        }
    }

    /** Records every notice so a test can assert "exactly once" behaviour. */
    static final class RecordingNotifier implements ActivityNotifier {
        final List<String> events = new ArrayList<String>();

        @Override
        public void onTierSettled(UUID playerId, int tier, int tiersPerDay, List<String> rewards) {
            events.add("tier:" + tier + "/" + tiersPerDay);
        }

        @Override
        public void onDailyLimitReached(UUID playerId, int tiersPerDay) {
            events.add("limit:" + tiersPerDay);
        }

        @Override
        public void onRewardsHeld(UUID playerId, int count, String reason) {
            events.add("held:" + count + ":" + reason);
        }

        @Override
        public void onRewardsNeedingReconciliation(UUID playerId, String detail) {
            events.add("reconcile:" + detail);
        }

        int count(String prefix) {
            int total = 0;
            for (String event : events) {
                if (event.startsWith(prefix)) {
                    total++;
                }
            }
            return total;
        }
    }
}

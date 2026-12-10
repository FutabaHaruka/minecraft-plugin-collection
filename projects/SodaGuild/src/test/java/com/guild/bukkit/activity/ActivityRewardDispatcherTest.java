package com.guild.bukkit.activity;

import org.junit.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ActivityRewardDispatcherTest {
    private static final UUID PLAYER = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final UUID OPERATOR = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
    private static final LocalDate DAY = LocalDate.of(2024, 1, 15);
    private static final long GUILD_ID = 42L;
    private static final Executor DIRECT = new Executor() {
        @Override
        public void execute(Runnable command) {
            command.run();
        }
    };

    @Test
    public void paysMoneyAndRecordsSuccess() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        actions.online.add(PLAYER);
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, money(500L));

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, report.getSucceeded());
        assertEquals(0, report.getPending());
        assertEquals(Arrays.asList(PLAYER + ":500"), actions.deposits);
        assertEquals(ActivityLedgerPort.RewardStatus.SUCCEEDED, ledger.outcomes.get(0).getStatus());
        assertEquals(item.getRecordId(), ledger.outcomes.get(0).getRecordId());
    }

    /** The claim must be durable before the effect runs, so the effect never precedes the claim. */
    @Test
    public void claimsTheRecordBeforePerformingTheEffect() {
        final List<String> order = new ArrayList<String>();
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions() {
            @Override
            public boolean depositMoney(UUID playerId, long amount) {
                order.add("effect");
                return super.depositMoney(playerId, amount);
            }
        };
        actions.online.add(PLAYER);
        ActivityLedgerPort.PendingReward item = seed(ledger, money(500L));
        ActivityLedgerPort port = new ClaimOrderLedger(ledger, order);
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, port, DIRECT, null);

        run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(Arrays.asList("claim", "effect"), order);
        assertEquals(1, actions.deposits.size());
    }

    /** A claim lost to another owner must never execute the reward. */
    @Test
    public void doesNotExecuteWhenTheClaimIsLost() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        actions.online.add(PLAYER);
        ActivityLedgerPort.PendingReward item = seed(ledger, money(500L));
        ActivityLedgerPort port = new ClaimOrderLedger(ledger, new ArrayList<String>()) {
            @Override
            public CompletableFuture<Boolean> claim(String recordId) {
                return CompletableFuture.completedFuture(Boolean.FALSE);
            }
        };
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, port, DIRECT, null);

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, report.getSkipped());
        assertTrue(actions.deposits.isEmpty());
    }

    /** A second pass over the same record cannot pay twice because the claim only succeeds once. */
    @Test
    public void aRepeatedPassCannotPayTwice() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        actions.online.add(PLAYER);
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, money(500L));

        run(dispatcher, PLAYER, Arrays.asList(item));
        run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, actions.deposits.size());
    }

    /** A missing economy keeps the item pending instead of paying it early. */
    @Test
    public void keepsMoneyPendingWhenTheEconomyIsUnavailable() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        actions.economyAvailable = false;
        actions.online.add(PLAYER);
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, money(500L));

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(0, report.getSucceeded());
        assertEquals(1, report.getPending());
        assertTrue(report.getHoldReason().contains("经济系统不可用"));
        assertTrue(actions.deposits.isEmpty());
        assertEquals(ActivityLedgerPort.RewardStatus.PENDING, ledger.statusOf(item.getRecordId()));
    }

    @Test
    public void keepsMoneyPendingWhenThePlayerIsOffline() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, money(500L));

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, report.getPending());
        assertTrue(report.getHoldReason().contains("不在线"));
        assertTrue(actions.deposits.isEmpty());
    }

    @Test
    public void explicitDeclineIsRecordedAsFailed() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        actions.online.add(PLAYER);
        actions.depositResult = false;
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, money(500L));

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, report.getFailed());
        assertEquals(ActivityLedgerPort.RewardStatus.FAILED, ledger.outcomes.get(0).getStatus());
    }

    /** An unknown Vault outcome must never be replayed automatically. */
    @Test
    public void unknownEconomyOutcomeNeedsReconciliation() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        actions.online.add(PLAYER);
        actions.depositFailure = new IllegalStateException("vault timeout");
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, money(500L));

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, report.getNeedsReconciliation());
        assertTrue(report.getReconciliationDetail().contains("待核对"));
        assertEquals(ActivityLedgerPort.RewardStatus.NEEDS_RECONCILIATION, ledger.outcomes.get(0).getStatus());
    }

    @Test
    public void grantsVanillaExperience() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        actions.online.add(PLAYER);
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, playerExperience(25L));

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, report.getSucceeded());
        assertEquals(Arrays.asList(PLAYER + ":25"), actions.experienceGrants);
    }

    @Test
    public void keepsVanillaExperiencePendingWhenOffline() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, playerExperience(25L));

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, report.getPending());
        assertTrue(actions.experienceGrants.isEmpty());
    }

    @Test
    public void runsConsoleCommandWithPlaceholders() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, 3,
                consoleCommand("say %player% 完成 %tier% 档 %guild_id%"));

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, report.getSucceeded());
        String expected = "say " + actions.playerName(PLAYER) + " 完成 3 档 " + GUILD_ID;
        assertEquals(Arrays.asList(expected), actions.consoleCommands);
    }

    /** A configured operator that is offline or lost OP keeps that one item pending. */
    @Test
    public void keepsOperatorCommandPendingWhenTheAccountIsUnusable() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        actions.operatorAvailable = false;
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, operatorCommand("say %player%"));

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, report.getPending());
        assertTrue(report.getHoldReason().contains("OP"));
        assertTrue(actions.operatorCommands.isEmpty());
        assertEquals(ActivityLedgerPort.RewardStatus.PENDING, ledger.statusOf(item.getRecordId()));
    }

    @Test
    public void runsOperatorCommandAsTheConfiguredAccount() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.PendingReward item = seed(ledger, operatorCommand("say %player%"));

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(1, report.getSucceeded());
        assertEquals(Arrays.asList(OPERATOR + ":say " + actions.playerName(PLAYER)), actions.operatorCommands);
    }

    /** One unusable item must not block the other items of the same tier. */
    @Test
    public void processesTheRestOfTheTierWhenOneItemIsHeld() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        actions.economyAvailable = false;
        actions.online.add(PLAYER);
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivityLedgerPort.SettlementResult result = ledger.settle(settlement(1,
                Arrays.asList(money(500L), playerExperience(25L)))).join();
        assertEquals(2, result.getPending().size());

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, result.getPending());

        assertEquals(1, report.getPending());
        assertEquals(1, report.getSucceeded());
        assertEquals(Arrays.asList(PLAYER + ":25"), actions.experienceGrants);
        assertTrue(report.isIncomplete());
    }

    @Test
    public void guildExperienceItemsAreNotDispatchedAgain() {
        ActivityTestSupport.FakeLedger ledger = new ActivityTestSupport.FakeLedger();
        ActivityTestSupport.FakeActions actions = new ActivityTestSupport.FakeActions();
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, DIRECT, null);
        ActivitySettings.Reward reward = settingsWith(Arrays.<Object>asList(
                reward("GUILD_EXPERIENCE", "amount", Long.valueOf(50L)))).rewardsForTier(1).get(0);
        ActivityLedgerPort.PendingReward item = new ActivityLedgerPort.PendingReward(
                "rec-1", PLAYER, GUILD_ID, DAY, 1, reward);

        ActivityRewardDispatcher.Report report = run(dispatcher, PLAYER, Arrays.asList(item));

        assertEquals(0, report.getSucceeded());
        assertTrue(ledger.outcomes.isEmpty());
    }

    /** Minimal ledger that records the claim/effect ordering. */
    private static class ClaimOrderLedger implements ActivityLedgerPort {
        private final ActivityLedgerPort delegate;
        private final List<String> order;

        private ClaimOrderLedger(ActivityLedgerPort delegate, List<String> order) {
            this.delegate = delegate;
            this.order = order;
        }

        @Override
        public boolean isAvailable() {
            return delegate.isAvailable();
        }

        @Override
        public String unavailabilityReason() {
            return delegate.unavailabilityReason();
        }

        @Override
        public CompletableFuture<DayState> loadDay(UUID playerId, LocalDate day) {
            return delegate.loadDay(playerId, day);
        }

        @Override
        public CompletableFuture<SettlementResult> settle(Settlement settlement) {
            return delegate.settle(settlement);
        }

        @Override
        public CompletableFuture<Void> checkpoint(List<Progress> progress) {
            return delegate.checkpoint(progress);
        }

        @Override
        public CompletableFuture<DayReport> report(UUID playerId, LocalDate day) {
            return delegate.report(playerId, day);
        }

        @Override
        public CompletableFuture<List<PendingReward>> loadPending(UUID playerId, LocalDate day) {
            return delegate.loadPending(playerId, day);
        }

        @Override
        public CompletableFuture<Void> recordRewardOutcome(RewardOutcome outcome) {
            return delegate.recordRewardOutcome(outcome);
        }

        @Override
        public CompletableFuture<Boolean> claim(String recordId) {
            order.add("claim");
            return delegate.claim(recordId);
        }
    }

    private static ActivityLedgerPort.Settlement settlement(int tier, List<ActivitySettings.Reward> rewards) {
        return new ActivityLedgerPort.Settlement(PLAYER, GUILD_ID, DAY, tier,
                tier * 1800000L, rewards);
    }

    /** Settles one tier through the ledger and returns the item it actually recorded. */
    private static ActivityLedgerPort.PendingReward seed(ActivityTestSupport.FakeLedger ledger,
                                                         ActivitySettings.Reward reward) {
        return seed(ledger, 1, reward);
    }

    private static ActivityLedgerPort.PendingReward seed(ActivityTestSupport.FakeLedger ledger, int tier,
                                                         ActivitySettings.Reward reward) {
        ActivityLedgerPort.SettlementResult result = ledger.settle(settlement(tier, Arrays.asList(reward))).join();
        assertEquals(1, result.getPending().size());
        return result.getPending().get(0);
    }

    private static ActivityRewardDispatcher.Report run(ActivityRewardDispatcher dispatcher, UUID playerId,
                                                       List<ActivityLedgerPort.PendingReward> pending) {
        return dispatcher.dispatch(playerId, pending).join();
    }

    private static ActivitySettings.Reward money(long amount) {
        return settingsWith(Arrays.<Object>asList(reward("MONEY", "amount", Long.valueOf(amount))))
                .rewardsForTier(1).get(0);
    }

    private static ActivitySettings.Reward playerExperience(long amount) {
        return settingsWith(Arrays.<Object>asList(reward("PLAYER_EXPERIENCE", "amount", Long.valueOf(amount))))
                .rewardsForTier(1).get(0);
    }

    private static ActivitySettings.Reward consoleCommand(String command) {
        Map<String, Object> item = reward("COMMAND", "command", command);
        item.put("executor", "CONSOLE");
        return settingsWith(Arrays.<Object>asList(item)).rewardsForTier(1).get(0);
    }

    private static ActivitySettings.Reward operatorCommand(String command) {
        Map<String, Object> item = reward("COMMAND", "command", command);
        item.put("executor", "OP");
        item.put("op-account", OPERATOR.toString());
        return settingsWith(Arrays.<Object>asList(item)).rewardsForTier(1).get(0);
    }

    private static ActivitySettings settingsWith(List<Object> rewards) {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("enabled", Boolean.TRUE);
        root.put("rewards", rewards);
        return ActivitySettings.fromValues(root, 5000L, 50L);
    }

    private static Map<String, Object> reward(String type, String key, Object value) {
        Map<String, Object> reward = new LinkedHashMap<String, Object>();
        reward.put("type", type);
        reward.put(key, value);
        return reward;
    }
}

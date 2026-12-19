package com.guild.bukkit.activity;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Executes the external reward items of one settled tier with a durable claim before every effect.
 *
 * <p>The order of one item is fixed:
 * <ol>
 *   <li>the availability preconditions are checked on the primary thread; an unavailable economy, an
 *       offline player or an unusable operator account leaves the item {@code PENDING} in storage and
 *       it is never claimed, so a later join can still retry it;</li>
 *   <li>the item is claimed through {@link ActivityLedgerPort#claim} from the primary thread, which
 *       atomically moves it from {@code PENDING} to {@code RUNNING}; a lost claim is never executed;</li>
 *   <li>the preconditions are checked once more after the claim, because the state may have changed
 *       while the claim was being written; a failure there releases the claim back to
 *       {@code PENDING} with an explicit "not executed" outcome;</li>
 *   <li>only then does the effect run, and its result is written back.</li>
 * </ol>
 *
 * <p>A crash between the effect and its result write leaves the record {@code RUNNING} instead of
 * {@code PENDING}: it is then never replayed automatically and shows up for an administrator. Without
 * this ordering a restart could pay a reward twice.
 *
 * <p>The guild experience is already committed by the settlement transaction before this runs, so
 * nothing here can roll it back. Every other item is handled independently, and the returned future
 * completes after the last result was written; every effect and every claim runs on the primary
 * thread.
 */
public final class ActivityRewardDispatcher {
    /** Aggregated outcome of one tier's external items. */
    public static final class Report {
        private int succeeded;
        private int pending;
        private int failed;
        private int needsReconciliation;
        private int skipped;
        private final Set<String> holdReasons = new LinkedHashSet<String>();
        private final List<String> reconciliationDetails = new ArrayList<String>();

        public int getSucceeded() {
            return succeeded;
        }

        public int getPending() {
            return pending;
        }

        public int getFailed() {
            return failed;
        }

        public int getNeedsReconciliation() {
            return needsReconciliation;
        }

        /** Items another owner had already claimed; this run must not execute them. */
        public int getSkipped() {
            return skipped;
        }

        /** Why items were held, for the explicit player acknowledgement. */
        public String getHoldReason() {
            StringBuilder joined = new StringBuilder();
            for (String reason : holdReasons) {
                if (joined.length() > 0) {
                    joined.append('、');
                }
                joined.append(reason);
            }
            return joined.toString();
        }

        public String getReconciliationDetail() {
            StringBuilder joined = new StringBuilder();
            for (String detail : reconciliationDetails) {
                if (joined.length() > 0) {
                    joined.append('；');
                }
                joined.append(detail);
            }
            return joined.toString();
        }

        /** True when at least one item still needs an external action or an administrator. */
        public boolean isIncomplete() {
            return pending > 0 || failed > 0 || needsReconciliation > 0;
        }
    }

    private final ActivityExternalActions actions;
    private final ActivityLedgerPort ledger;
    private final Executor primaryThread;
    private final Logger logger;

    public ActivityRewardDispatcher(ActivityExternalActions actions, ActivityLedgerPort ledger,
                                    Executor primaryThread, Logger logger) {
        if (actions == null || ledger == null || primaryThread == null) {
            throw new NullPointerException("actions, ledger and primaryThread are required");
        }
        this.actions = actions;
        this.ledger = ledger;
        this.primaryThread = primaryThread;
        this.logger = logger;
    }

    /**
     * Claims and dispatches every item of one player, one at a time so the claims stay ordered.
     * May be called from any thread; every claim and effect is moved to the primary thread.
     */
    public CompletableFuture<Report> dispatch(UUID playerId, List<ActivityLedgerPort.PendingReward> pending) {
        final Report report = new Report();
        if (pending == null || pending.isEmpty()) {
            return CompletableFuture.completedFuture(report);
        }
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (final ActivityLedgerPort.PendingReward item : pending) {
            if (item == null || item.getReward() == null) {
                continue;
            }
            if (item.getReward().getType() == ActivitySettings.RewardType.GUILD_EXPERIENCE) {
                // Committed inside the settlement transaction; there is nothing left to do here.
                continue;
            }
            chain = chain.thenCompose(ignored -> dispatchOne(playerId, item, report));
        }
        return chain.thenApply(ignored -> report);
    }

    private CompletableFuture<Void> dispatchOne(final UUID playerId,
                                                final ActivityLedgerPort.PendingReward item,
                                                final Report report) {
        final String recordId = item.getRecordId();
        if (recordId == null) {
            report.failed++;
            return CompletableFuture.completedFuture(null);
        }
        return onPrimaryThread(() -> precondition(playerId, item)).thenCompose(held -> {
            if (held != null) {
                // Never claimed: the stored row stays PENDING and a later join can retry it.
                tally(report, held);
                return CompletableFuture.completedFuture(null);
            }
            return claim(item).thenCompose(claimed -> {
                if (!Boolean.TRUE.equals(claimed)) {
                    report.skipped++;
                    return CompletableFuture.completedFuture(null);
                }
                return onPrimaryThread(() -> execute(playerId, item)).thenCompose(outcome -> {
                    tally(report, outcome);
                    return record(recordId, outcome);
                });
            });
        });
    }

    /**
     * Availability of one item without performing it, or {@code null} when it may run. Checked before
     * the claim and again after it.
     */
    private Outcome precondition(UUID playerId, ActivityLedgerPort.PendingReward item) {
        ActivitySettings.Reward reward = item.getReward();
        switch (reward.getType()) {
            case MONEY:
                if (!actions.economyAvailable()) {
                    return new Outcome(ActivityLedgerPort.RewardStatus.PENDING, "经济系统不可用");
                }
                if (!actions.isOnline(playerId)) {
                    return new Outcome(ActivityLedgerPort.RewardStatus.PENDING, "玩家不在线");
                }
                return null;
            case PLAYER_EXPERIENCE:
                if (!actions.isOnline(playerId)) {
                    return new Outcome(ActivityLedgerPort.RewardStatus.PENDING, "玩家不在线");
                }
                return null;
            case COMMAND:
                if (reward.getCommand() == null) {
                    return new Outcome(ActivityLedgerPort.RewardStatus.FAILED, "命令模板缺失");
                }
                if (reward.getExecutor() == ActivitySettings.Executor.OP) {
                    if (reward.getOpAccount() == null) {
                        return new Outcome(ActivityLedgerPort.RewardStatus.FAILED, "未配置 op-account");
                    }
                    if (!actions.canRunOperatorCommand(reward.getOpAccount())) {
                        return new Outcome(ActivityLedgerPort.RewardStatus.PENDING,
                                "指定 OP 账户不在线或已失去 OP");
                    }
                }
                return null;
            default:
                return null;
        }
    }

    /** Runs one effect on the primary thread and completes with its explicit outcome. */
    private CompletableFuture<Outcome> onPrimaryThread(final Supplier<Outcome> effect) {
        final CompletableFuture<Outcome> result = new CompletableFuture<Outcome>();
        try {
            primaryThread.execute(() -> {
                try {
                    result.complete(effect.get());
                } catch (Throwable failure) {
                    // An unexpected failure after the claim: the outcome is unknown, never retried.
                    result.complete(new Outcome(ActivityLedgerPort.RewardStatus.NEEDS_RECONCILIATION,
                            "执行结果待核对: " + describe(failure)));
                }
            });
        } catch (RuntimeException failure) {
            result.complete(new Outcome(ActivityLedgerPort.RewardStatus.NEEDS_RECONCILIATION,
                    "无法在主线程执行: " + describe(failure)));
        }
        return result;
    }

    /**
     * Claims the item on the primary thread, passing the loaded item to the ledger so it can
     * re-check the policy at the dispatch point. A ledger that only supports id claims inherits
     * the default method and behaves as before.
     */
    private CompletableFuture<Boolean> claim(final ActivityLedgerPort.PendingReward item) {
        final CompletableFuture<Boolean> result = new CompletableFuture<Boolean>();
        final String recordId = item.getRecordId();
        try {
            primaryThread.execute(() -> {
                try {
                    CompletableFuture<Boolean> claimed = ledger.claim(item);
                    if (claimed == null) {
                        result.complete(Boolean.FALSE);
                        return;
                    }
                    claimed.whenComplete((value, failure) -> {
                        if (failure != null) {
                            if (logger != null) {
                                logger.warning("公会在线奖励认领结果待核对，record=" + recordId + "："
                                        + describe(failure));
                            }
                            result.complete(Boolean.FALSE);
                        } else {
                            result.complete(value == null ? Boolean.FALSE : value);
                        }
                    });
                } catch (RuntimeException failure) {
                    // The claim may or may not have been written; never execute without a positive answer.
                    if (logger != null) {
                        logger.warning("无法认领公会在线奖励发放，record=" + recordId + "：" + describe(failure));
                    }
                    result.complete(Boolean.FALSE);
                }
            });
        } catch (RuntimeException failure) {
            result.complete(Boolean.FALSE);
        }
        return result;
    }

    private static final class Outcome {
        private final ActivityLedgerPort.RewardStatus status;
        private final String detail;

        private Outcome(ActivityLedgerPort.RewardStatus status, String detail) {
            this.status = status;
            this.detail = detail == null ? "" : detail;
        }
    }

    private static void tally(Report report, Outcome outcome) {
        switch (outcome.status) {
            case SUCCEEDED:
                report.succeeded++;
                break;
            case PENDING:
                report.pending++;
                if (outcome.detail.length() > 0) {
                    report.holdReasons.add(outcome.detail);
                }
                break;
            case FAILED:
                report.failed++;
                break;
            default:
                report.needsReconciliation++;
                if (outcome.detail.length() > 0) {
                    report.reconciliationDetails.add(outcome.detail);
                }
                break;
        }
    }

    /** Re-checks availability after the claim, then performs the effect. */
    private Outcome execute(UUID playerId, ActivityLedgerPort.PendingReward item) {
        Outcome held = precondition(playerId, item);
        if (held != null) {
            return held;
        }
        switch (item.getReward().getType()) {
            case MONEY:
                return money(playerId, item.getReward());
            case PLAYER_EXPERIENCE:
                return playerExperience(playerId, item.getReward());
            case COMMAND:
                return command(playerId, item);
            default:
                return new Outcome(ActivityLedgerPort.RewardStatus.SUCCEEDED, "");
        }
    }

    private Outcome money(UUID playerId, ActivitySettings.Reward reward) {
        try {
            if (actions.depositMoney(playerId, reward.getAmount())) {
                return new Outcome(ActivityLedgerPort.RewardStatus.SUCCEEDED, "");
            }
            return new Outcome(ActivityLedgerPort.RewardStatus.FAILED, "Vault 明确拒绝入账");
        } catch (RuntimeException failure) {
            // The provider may have applied the payout before throwing.
            return new Outcome(ActivityLedgerPort.RewardStatus.NEEDS_RECONCILIATION,
                    "金币 " + reward.getAmount() + " 入账结果待核对: " + describe(failure));
        }
    }

    private Outcome playerExperience(UUID playerId, ActivitySettings.Reward reward) {
        try {
            actions.givePlayerExperience(playerId, (int) reward.getAmount());
            return new Outcome(ActivityLedgerPort.RewardStatus.SUCCEEDED, "");
        } catch (RuntimeException failure) {
            return new Outcome(ActivityLedgerPort.RewardStatus.NEEDS_RECONCILIATION,
                    "原版经验 " + reward.getAmount() + " 发放结果待核对: " + describe(failure));
        }
    }

    private Outcome command(UUID playerId, ActivityLedgerPort.PendingReward item) {
        ActivitySettings.Reward reward = item.getReward();
        String playerName = actions.playerName(playerId);
        String rendered = reward.getCommand().render(playerName, playerId, item.getTier(), item.getGuildId());
        if (reward.getExecutor() == ActivitySettings.Executor.OP) {
            try {
                if (actions.runOperatorCommand(reward.getOpAccount(), rendered)) {
                    return new Outcome(ActivityLedgerPort.RewardStatus.SUCCEEDED, "");
                }
                return new Outcome(ActivityLedgerPort.RewardStatus.FAILED, "指定 OP 命令未被接受");
            } catch (RuntimeException failure) {
                return new Outcome(ActivityLedgerPort.RewardStatus.NEEDS_RECONCILIATION,
                        "指定 OP 命令执行结果待核对: " + describe(failure));
            }
        }
        try {
            if (actions.runConsoleCommand(rendered)) {
                return new Outcome(ActivityLedgerPort.RewardStatus.SUCCEEDED, "");
            }
            return new Outcome(ActivityLedgerPort.RewardStatus.FAILED, "控制台命令未被接受");
        } catch (RuntimeException failure) {
            return new Outcome(ActivityLedgerPort.RewardStatus.NEEDS_RECONCILIATION,
                    "控制台命令执行结果待核对: " + describe(failure));
        }
    }

    /** Writes the final state of one claimed item back to the ledger. */
    private CompletableFuture<Void> record(final String recordId, final Outcome outcome) {
        try {
            return ledger.recordRewardOutcome(
                    new ActivityLedgerPort.RewardOutcome(recordId, outcome.status, outcome.detail))
                    .whenComplete((ignored, failure) -> {
                        if (failure != null && logger != null) {
                            logger.warning("无法记录公会在线奖励发放状态，record=" + recordId + "："
                                    + describe(failure));
                        }
                    });
        } catch (RuntimeException failure) {
            if (logger != null) {
                logger.warning("无法提交公会在线奖励发放状态，record=" + recordId + "：" + describe(failure));
            }
            return CompletableFuture.completedFuture(null);
        }
    }

    private static String describe(Throwable failure) {
        if (failure == null) {
            return "未知错误";
        }
        String message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null ? "" : "(" + message + ")");
    }
}

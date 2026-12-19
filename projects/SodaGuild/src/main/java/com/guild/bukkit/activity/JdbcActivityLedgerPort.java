package com.guild.bukkit.activity;

import com.guild.bukkit.service.AsyncGuildOperations;
import com.guild.persistence.ActivityProgress;
import com.guild.persistence.ActivityRewardItem;
import com.guild.persistence.ActivityRewardSpec;
import com.guild.persistence.ActivityRewardState;
import com.guild.persistence.ActivityRewardType;
import com.guild.persistence.ActivitySchema;
import com.guild.persistence.ActivitySettlementRequest;
import com.guild.persistence.ActivitySettlementResult;
import com.guild.persistence.GuildActivityRepository;
import com.guild.persistence.PersistenceException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;
import javax.sql.DataSource;

/**
 * JDBC implementation of {@link ActivityLedgerPort}.
 *
 * <p>Every method enqueues its work on the plugin's single database writer through
 * {@link AsyncGuildOperations} and must therefore be invoked from the primary thread; the returned future
 * completes on the writer thread and must not touch Bukkit.</p>
 *
 * <p>A settlement additionally publishes the committed guild aggregate into the guild cache, so guild
 * experience granted by this module is visible to the existing level and buff observers without a reload.</p>
 *
 * <p>{@link #isAvailable()} and {@link #unavailabilityReason()} only read a cached probe result, so they are
 * safe on the primary thread. {@link #initialize()} performs the probe and parks interrupted dispatches; it
 * must run before the first dispatch.</p>
 */
public final class JdbcActivityLedgerPort implements ActivityLedgerPort {
    private static final String AVAILABLE = "";
    private static final String NOT_INITIALIZED = "活动账本尚未完成初始化。";
    private static final String INTERRUPTED_DETAIL = "服务停止时该奖励项仍在执行中，结果待核对，请勿重复发放";

    private final DataSource dataSource;
    private final AsyncGuildOperations operations;
    private final GuildActivityRepository repository;
    private final Supplier<ActivitySettings> settingsSource;

    /** {@code null} until {@link #initialize()} completes; then {@code ""} or the diagnostic reason. */
    private volatile String availability;

    /**
     * @param settingsSource the current activity configuration, evaluated lazily so a reload is picked up
     *                       without rewiring this port
     */
    public JdbcActivityLedgerPort(DataSource dataSource, AsyncGuildOperations operations,
                                  Supplier<ActivitySettings> settingsSource) {
        if (dataSource == null) { throw new NullPointerException("dataSource"); }
        if (operations == null) { throw new NullPointerException("operations"); }
        if (settingsSource == null) { throw new NullPointerException("settingsSource"); }
        this.dataSource = dataSource;
        this.operations = operations;
        this.repository = new GuildActivityRepository(dataSource);
        this.settingsSource = settingsSource;
    }

    /**
     * Probes the activity tables and parks every reward item that was mid-flight when the process stopped,
     * before anything is dispatched.
     *
     * @return {@code true} when the ledger is usable; {@code false} when the tables are missing, in which
     *         case the caller must disable the module and report {@link #unavailabilityReason()}
     */
    public CompletableFuture<Boolean> initialize() {
        return operations.storageTask(() -> {
            String reason = probeAvailability();
            if (!reason.isEmpty()) {
                availability = reason;
                return Boolean.FALSE;
            }
            repository.markInFlightItemsUncertain(INTERRUPTED_DETAIL);
            availability = AVAILABLE;
            return Boolean.TRUE;
        });
    }

    @Override
    public boolean isAvailable() {
        return AVAILABLE.equals(availability);
    }

    @Override
    public String unavailabilityReason() {
        String known = availability;
        return known == null ? NOT_INITIALIZED : known;
    }

    private String probeAvailability() {
        try (Connection connection = dataSource.getConnection()) {
            List<String> missing = ActivitySchema.missingTables(connection);
            if (missing.isEmpty()) {
                return AVAILABLE;
            }
            return "数据库缺少活动账本表 " + join(missing) + "，请开启自动迁移或手工补齐后再启用。";
        } catch (SQLException exception) {
            return "无法检查活动账本表：" + exception.getMessage();
        }
    }

    @Override
    public CompletableFuture<DayState> loadDay(final UUID playerId, final LocalDate day) {
        if (playerId == null || day == null) {
            return CompletableFuture.completedFuture(DayState.empty());
        }
        return operations.storageTask(() -> {
            ActivityProgress progress = repository.findProgress(playerId, day).orElse(null);
            if (progress == null) {
                return DayState.empty();
            }
            return new DayState(progress.getGuildId(), progress.getSettledTiers(), progress.getAccumulatedMillis());
        });
    }

    @Override
    public CompletableFuture<SettlementResult> settle(final Settlement settlement) {
        if (settlement == null) {
            throw new NullPointerException("settlement");
        }
        if (operations.hasPendingGuildWrite(settlement.getGuildId())) {
            return CompletableFuture.completedFuture(new SettlementResult(Outcome.REJECTED_BUSY, 0,
                    Collections.emptyList(), "公会已有写入等待发布"));
        }
        final ActivitySettlementRequest request = toRequest(settlement, settingsSource.get());
        CompletableFuture<ActivitySettlementResult> committed = operations.managedStorageChange(
                settlement.getGuildId(), () -> repository.settle(request), false,
                ActivitySettlementResult::getGuild);
        return committed.handle((result, failure) -> {
            if (failure != null) {
                Throwable cause = unwrap(failure);
                if (cause instanceof PersistenceException.CommitUncertainException) {
                    return new SettlementResult(Outcome.UNCERTAIN, 0, Collections.<PendingReward>emptyList(),
                            "提交回执不明：" + cause.getMessage());
                }
                throw new CompletionException(cause);
            }
            return toSettlementResult(settlement, result);
        });
    }

    @Override
    public CompletableFuture<Void> checkpoint(final List<Progress> progress) {
        if (progress == null || progress.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        final long now = System.currentTimeMillis();
        final List<ActivityProgress> rows = new ArrayList<ActivityProgress>(progress.size());
        for (Progress entry : progress) {
            if (entry == null || entry.getPlayerId() == null || entry.getDay() == null) {
                continue;
            }
            // A player without a guild accrues nothing, so there is no row to keep for the day.
            if (entry.getGuildId() <= 0L) {
                continue;
            }
            rows.add(new ActivityProgress(entry.getPlayerId(), entry.getDay(), entry.getGuildId(),
                    entry.getAccumulatedMillis(), entry.getSettledTiers(), now));
        }
        if (rows.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return operations.storageTask(() -> {
            repository.saveProgressBatch(rows);
            return null;
        });
    }

    @Override
    public CompletableFuture<DayReport> report(final UUID playerId, final LocalDate day) {
        if (playerId == null || day == null) {
            return CompletableFuture.completedFuture(DayReport.empty());
        }
        return operations.storageTask(() -> {
            ActivityProgress progress = repository.findProgress(playerId, day).orElse(null);
            List<RewardLine> lines = new ArrayList<>();
            repository.listCreditedExperience(playerId, day).forEach((tier, amount) -> lines.add(
                    new RewardLine(tier, "guild-experience", ActivitySettings.RewardType.GUILD_EXPERIENCE,
                            amount, RewardStatus.SUCCEEDED, "")));
            for (ActivityRewardItem item : repository.listRewardItems(playerId, day)) {
                lines.add(new RewardLine(item.getTierIndex(), item.getRewardId(), toRewardType(item.getType()),
                        item.getAmount() == null ? 0L : item.getAmount().longValue(),
                        toStatus(item.getState()), item.getDetail()));
            }
            return new DayReport(progress == null ? 0 : progress.getSettledTiers(),
                    progress == null ? 0L : progress.getAccumulatedMillis(), lines);
        });
    }

    @Override
    public CompletableFuture<List<PendingReward>> loadPending(final UUID playerId, final LocalDate day) {
        if (playerId == null || day == null) {
            return CompletableFuture.completedFuture(Collections.<PendingReward>emptyList());
        }
        return operations.storageTask(() -> {
            ActivitySettings settings = settingsSource.get();
            List<PendingReward> pending = new ArrayList<PendingReward>();
            if (settings == null || !settings.isEnabled()) {
                // Module disabled: nothing is dispatched and nothing is parked; rows stay PENDING
                // so a later re-enable with the same policy can still pay them.
                return pending;
            }
            for (ActivityRewardItem item : repository.listPendingItems(playerId, day, 256)) {
                ActivitySettings.Reward reward = findReward(settings, item.getTierIndex(), item.getRewardId());
                if (reward == null || toRewardType(reward.getType()) != item.getType()
                        || !java.util.Objects.equals(storedAmount(reward), item.getAmount())
                        || !policySignature(reward).equals(item.getPolicySignature())) {
                    // A row settled under a policy that is no longer configured must not be
                    // executed under the new one, nor stay PENDING and block later rows.
                    repository.parkPendingRewardItem(item.getRecordId(), item.getPolicySignature(),
                            mismatchDetail(item, reward));
                    continue;
                }
                pending.add(new PendingReward(item.getRecordId(), item.getPlayerId(), item.getGuildId(),
                        item.getActivityDate(), item.getTierIndex(), reward));
            }
            return pending;
        });
    }

    private static String mismatchDetail(ActivityRewardItem item, ActivitySettings.Reward configured) {
        if (configured == null) {
            return "奖励项已从当前策略移除，禁止自动执行，需人工核对（record=" + item.getRecordId() + "）";
        }
        if (toRewardType(configured.getType()) != item.getType()) {
            return "奖励类型已变更，禁止自动执行，需人工核对（record=" + item.getRecordId() + "）";
        }
        return "奖励策略已变更（金额或模板与结算时不一致），禁止自动执行，需人工核对（record="
                + item.getRecordId() + "）";
    }

    @Override
    public CompletableFuture<Boolean> claim(final String recordId) {
        if (recordId == null || recordId.isEmpty()) {
            return CompletableFuture.completedFuture(Boolean.FALSE);
        }
        return operations.storageTask(() -> Boolean.valueOf(repository.claimRewardItem(recordId)));
    }

    @Override
    public CompletableFuture<Boolean> claim(final PendingReward item) {
        if (item == null || item.getRecordId() == null || item.getRecordId().isEmpty()
                || item.getReward() == null) {
            return CompletableFuture.completedFuture(Boolean.FALSE);
        }
        return operations.storageTask(() -> {
            ActivitySettings settings = settingsSource.get();
            if (settings == null || !settings.isEnabled()) {
                // Module disabled: never execute, and never park a row on account of the switch.
                return Boolean.FALSE;
            }
            ActivitySettings.Reward configured = findReward(settings, item.getTier(), item.getReward().getId());
            if (configured == null || !policySignature(configured).equals(policySignature(item.getReward()))) {
                // The configuration changed after the item was loaded: never execute it. The row
                // was settled under the item's own fingerprint, so that is the CAS guard.
                repository.parkPendingRewardItem(item.getRecordId(), policySignature(item.getReward()),
                        mismatchDetail(item.getRecordId()));
                return Boolean.FALSE;
            }
            return Boolean.valueOf(repository.claimRewardItem(item.getRecordId()));
        });
    }

    private static String mismatchDetail(String recordId) {
        return "奖励策略已变更，原待发记录与当前策略不吻合，禁止自动执行，需人工核对（record=" + recordId + "）";
    }

    @Override
    public CompletableFuture<Void> recordRewardOutcome(final RewardOutcome outcome) {
        if (outcome == null) {
            return CompletableFuture.completedFuture(null);
        }
        final String recordId = outcome.getRecordId();
        if (recordId == null || recordId.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        final RewardStatus status = outcome.getStatus();
        final String detail = outcome.getDetail();
        return operations.storageTask(() -> {
            switch (status) {
                case SUCCEEDED:
                    repository.completeRewardItem(recordId, ActivityRewardState.SUCCEEDED, detail);
                    break;
                case FAILED:
                    repository.completeRewardItem(recordId, ActivityRewardState.FAILED, detail);
                    break;
                case NEEDS_RECONCILIATION:
                    repository.completeRewardItem(recordId, ActivityRewardState.UNCERTAIN, detail);
                    break;
                case PENDING:
                    repository.releaseRewardItem(recordId, detail);
                    break;
                default:
                    break;
            }
            return null;
        });
    }

    // ------------------------------------------------------------------ mapping

    private static ActivitySettings.Reward findReward(ActivitySettings settings, int tier, String rewardId) {
        if (settings == null || rewardId == null) {
            return null;
        }
        for (ActivitySettings.Reward reward : settings.rewardsForTier(tier)) {
            if (rewardId.equals(reward.getId())) {
                return reward;
            }
        }
        return null;
    }

    private static ActivitySettlementRequest toRequest(Settlement settlement, ActivitySettings settings) {
        long guildExperience = 0L;
        ActivitySettlementRequest.Builder builder = ActivitySettlementRequest.builder(
                        settlement.getPlayerId(), settlement.getDay(), settlement.getTier(), settlement.getGuildId())
                .accumulatedMillis(settlement.getUnsettledMillis())
                .intervalMillis(settings.getIntervalMillis())
                .dailyTierLimit(settings.getTiersPerDay());
        for (ActivitySettings.Reward reward : settlement.getRewards()) {
            if (reward.getType() == ActivitySettings.RewardType.GUILD_EXPERIENCE) {
                try {
                    guildExperience = Math.addExact(guildExperience, reward.getAmount());
                } catch (ArithmeticException overflow) {
                    throw new IllegalArgumentException("公会经验奖励合计超出上限", overflow);
                }
                continue;
            }
            builder.reward(new ActivityRewardSpec(toRewardType(reward.getType()),
                    storedAmount(reward),
                    reward.getId(), policySignature(reward)));
        }
        return builder.guildExperience(guildExperience).build();
    }

    private static SettlementResult toSettlementResult(Settlement settlement, ActivitySettlementResult result) {
        Outcome outcome;
        switch (result.getStatus()) {
            case APPLIED:
                outcome = Outcome.SETTLED;
                break;
            case ALREADY_SETTLED:
                outcome = Outcome.DUPLICATE;
                break;
            case GUILD_MISMATCH:
                outcome = Outcome.REJECTED_NO_GUILD;
                break;
            case CAP_REACHED:
                outcome = Outcome.REJECTED_CAP;
                break;
            default:
                outcome = Outcome.REJECTED_CONFLICT;
                break;
        }
        List<PendingReward> pending = new ArrayList<PendingReward>();
        String detail = "";
        if (outcome == Outcome.SETTLED) {
            Map<String, ActivitySettings.Reward> configured = new LinkedHashMap<String, ActivitySettings.Reward>();
            for (ActivitySettings.Reward reward : settlement.getRewards()) {
                configured.put(reward.getId(), reward);
            }
            for (ActivityRewardItem item : result.getRewardItems()) {
                ActivitySettings.Reward reward = configured.get(item.getRewardId());
                if (reward == null) {
                    detail = "奖励配置已变化，部分待发项保留在账本中";
                    continue;
                }
                pending.add(new PendingReward(item.getRecordId(), item.getPlayerId(), item.getGuildId(),
                        item.getActivityDate(), item.getTierIndex(), reward));
            }
        }
        return new SettlementResult(outcome, result.getSettledTiers(), pending, detail);
    }

    private static Long storedAmount(ActivitySettings.Reward reward) {
        return reward.getType() == ActivitySettings.RewardType.COMMAND ? null : reward.getAmount();
    }

    private static String policySignature(ActivitySettings.Reward reward) {
        String policy = reward.getType().name() + '\n' + reward.getAmount() + '\n'
                + (reward.getExecutor() == null ? "null" : reward.getExecutor().name()) + '\n'
                + (reward.getOpAccount() == null ? "null" : reward.getOpAccount().toString()) + '\n'
                + (reward.getCommand() == null ? "" : reward.getCommand().getRaw());
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(policy.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
        StringBuilder signature = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            signature.append(Character.forDigit((value >>> 4) & 15, 16));
            signature.append(Character.forDigit(value & 15, 16));
        }
        return signature.toString();
    }

    private static ActivityRewardType toRewardType(ActivitySettings.RewardType type) {
        return ActivityRewardType.valueOf(type.name());
    }

    private static ActivitySettings.RewardType toRewardType(ActivityRewardType type) {
        return ActivitySettings.RewardType.valueOf(type.name());
    }

    private static RewardStatus toStatus(ActivityRewardState state) {
        switch (state) {
            case IN_PROGRESS:
                return RewardStatus.RUNNING;
            case SUCCEEDED:
                return RewardStatus.SUCCEEDED;
            case FAILED:
                return RewardStatus.FAILED;
            case UNCERTAIN:
                return RewardStatus.NEEDS_RECONCILIATION;
            default:
                return RewardStatus.PENDING;
        }
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    private static String join(List<String> values) {
        StringBuilder text = new StringBuilder();
        for (String value : values) {
            if (text.length() > 0) {
                text.append('、');
            }
            text.append(value);
        }
        return text.toString();
    }
}

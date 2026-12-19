package com.guild.bukkit.activity;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Persistence port for the guild online reward ledger.
 *
 * <p>The runtime owns time accounting and configuration; this port owns everything that must
 * survive a restart: the per-player daily tier count and duration, the idempotency key
 * {@code player + day + tier + reward item}, and the per-item dispatch state of external rewards.
 *
 * <p>Every method is asynchronous and is expected to run on the plugin's single database writer.
 * The returned future completes on that writer thread; the runtime always hops back to the primary
 * thread before touching its own state.
 */
public interface ActivityLedgerPort {
    /** {@code true} when the activity tables exist and the ledger can be used. */
    boolean isAvailable();

    /** A short diagnostic used when {@link #isAvailable()} is {@code false}. */
    String unavailabilityReason();

    /**
     * Reads the stored progress of one player for one day. A player with no row reports
     * {@code guildId = 0}, {@code settledTiers = 0} and {@code accumulatedMillis = 0}.
     */
    CompletableFuture<DayState> loadDay(UUID playerId, LocalDate day);

    /**
     * Settles one completed tier inside one transaction: it re-verifies membership and the daily
     * cap, applies the guild experience increment, and records the tier together with every reward
     * item under the unique key. Items that need an external action are returned as
     * {@link PendingReward}s; nothing is paid out before this future completes successfully.
     */
    CompletableFuture<SettlementResult> settle(Settlement settlement);

    /**
     * Persists the partial progress of several players; used by the periodic checkpoint, by a clean
     * quit and by the shutdown tail.
     *
     * <p>The final shutdown checkpoint is invoked on the primary thread while the plugin is being
     * disabled, so an implementation must enqueue the write on the database writer synchronously
     * from the calling thread. It must not require a later primary-thread scheduler callback,
     * because none runs after disable.
     */
    CompletableFuture<Void> checkpoint(List<Progress> progress);

    /** The stored day report used by the activity page and the admin reconciliation view. */
    CompletableFuture<DayReport> report(UUID playerId, LocalDate day);

    /**
     * Every item of that day that is still {@code PENDING}, so a player who rejoins (or is online at
     * startup) can have held rewards executed once the external condition recovered. Items in
     * {@code NEEDS_RECONCILIATION} must not be returned: they are never replayed automatically.
     */
    CompletableFuture<List<PendingReward>> loadPending(UUID playerId, LocalDate day);

    /**
     * Records the outcome of one external reward item so a restart cannot replay it blindly.
     *
     * <p>{@link RewardStatus#PENDING} is the explicit "not executed" answer written after a claim
     * was taken: the implementation must move the row from {@code RUNNING} back to {@code PENDING}
     * with a compare-and-set, otherwise a held reward could never be retried on a later join.
     */
    CompletableFuture<Void> recordRewardOutcome(RewardOutcome outcome);

    /**
     * Atomically claims one recorded item for execution by moving it from {@code PENDING} to
     * {@code RUNNING}.
     *
     * <p>This is the durable guard against a double payout and must be committed <em>before</em> the
     * external effect runs. The result is {@code true} only for the single caller that won the
     * compare-and-set; {@code false} means another owner already claimed it, or it is no longer
     * pending, and the item must not be executed.
     *
     * <p>An item left {@code RUNNING} by a crash is therefore never replayed automatically. It must
     * be surfaced for reconciliation; on startup an implementation may move stale
     * {@code RUNNING} rows to {@code NEEDS_RECONCILIATION}.
     *
     * <p>The caller invokes this from the primary thread, so an implementation may use the plugin's
     * main-thread storage entry point; it must enqueue the write synchronously instead of requiring a
     * later scheduler callback.
     */
    CompletableFuture<Boolean> claim(String recordId);

    /**
     * Claims one loaded pending item. Implementations that store the approved policy with the item
     * re-check it here, at the dispatch point, so a reward whose configuration changed after the
     * item was loaded is never executed under the new template; a plain id claim is the default.
     */
    default CompletableFuture<Boolean> claim(PendingReward item) {
        return claim(item.getRecordId());
    }

    /** Stored day progress of one player. */
    final class DayState {
        private final long guildId;
        private final int settledTiers;
        private final long accumulatedMillis;

        public DayState(long guildId, int settledTiers, long accumulatedMillis) {
            this.guildId = guildId;
            this.settledTiers = Math.max(0, settledTiers);
            this.accumulatedMillis = Math.max(0L, accumulatedMillis);
        }

        public static DayState empty() {
            return new DayState(0L, 0, 0L);
        }

        public long getGuildId() {
            return guildId;
        }

        public int getSettledTiers() {
            return settledTiers;
        }

        public long getAccumulatedMillis() {
            return accumulatedMillis;
        }
    }

    /** One tier settlement request. */
    final class Settlement {
        private final UUID playerId;
        private final long guildId;
        private final LocalDate day;
        private final int tier;
        private final long unsettledMillis;
        private final List<ActivitySettings.Reward> rewards;

        public Settlement(UUID playerId, long guildId, LocalDate day, int tier, long unsettledMillis,
                          List<ActivitySettings.Reward> rewards) {
            this.playerId = playerId;
            this.guildId = guildId;
            this.day = day;
            this.tier = tier;
            this.unsettledMillis = Math.max(0L, unsettledMillis);
            this.rewards = Collections.unmodifiableList(new ArrayList<ActivitySettings.Reward>(rewards));
        }

        public UUID getPlayerId() {
            return playerId;
        }

        public long getGuildId() {
            return guildId;
        }

        public LocalDate getDay() {
            return day;
        }

        /** The 1-based tier index of the day. */
        public int getTier() {
            return tier;
        }

        /**
         * Current progress toward the next tier. The ledger must verify this is at least the current
         * interval and persist {@code unsettledMillis - interval} atomically with the tier claim.
         */
        public long getUnsettledMillis() {
            return unsettledMillis;
        }

        public List<ActivitySettings.Reward> getRewards() {
            return rewards;
        }
    }

    /** Result codes of one settlement attempt. */
    enum Outcome {
        /** The tier was written and its items are recorded. */
        SETTLED,
        /** The unique key already existed; nothing was written twice. */
        DUPLICATE,
        /** The daily cap was already reached, so nothing was written. */
        REJECTED_CAP,
        /** The player is no longer a member of that guild, so nothing was written. */
        REJECTED_NO_GUILD,
        /**
         * A concurrent write for the same guild is already in flight, so nothing was written. The
         * caller keeps the accumulated time and retries shortly; this is not a reconciliation case.
         */
        REJECTED_BUSY,
        /** A concurrent change or a failed precondition; nothing was written. */
        REJECTED_CONFLICT,
        /** The transaction outcome is unknown; the caller must not retry automatically. */
        UNCERTAIN
    }

    /** One settlement attempt result. */
    final class SettlementResult {
        private final Outcome outcome;
        private final int settledTiers;
        private final List<PendingReward> pending;
        private final String detail;

        public SettlementResult(Outcome outcome, int settledTiers, List<PendingReward> pending, String detail) {
            this.outcome = outcome;
            this.settledTiers = Math.max(0, settledTiers);
            this.pending = pending == null ? Collections.<PendingReward>emptyList()
                    : Collections.unmodifiableList(new ArrayList<PendingReward>(pending));
            this.detail = detail == null ? "" : detail;
        }

        public Outcome getOutcome() {
            return outcome;
        }

        /** The authoritative settled tier count of the day after this attempt. */
        public int getSettledTiers() {
            return settledTiers;
        }

        public List<PendingReward> getPending() {
            return pending;
        }

        public String getDetail() {
            return detail;
        }
    }

    /** One external reward item waiting for its main-thread dispatch. */
    final class PendingReward {
        private final String recordId;
        private final UUID playerId;
        private final long guildId;
        private final LocalDate day;
        private final int tier;
        private final ActivitySettings.Reward reward;

        public PendingReward(String recordId, UUID playerId, long guildId, LocalDate day, int tier,
                             ActivitySettings.Reward reward) {
            this.recordId = recordId;
            this.playerId = playerId;
            this.guildId = guildId;
            this.day = day;
            this.tier = tier;
            this.reward = reward;
        }

        /** The guild the tier was settled for; used by the {@code %guild_id%} placeholder. */
        public long getGuildId() {
            return guildId;
        }

        /** Stable ledger record id, used when the dispatch outcome is written back. */
        public String getRecordId() {
            return recordId;
        }

        public UUID getPlayerId() {
            return playerId;
        }

        public LocalDate getDay() {
            return day;
        }

        public int getTier() {
            return tier;
        }

        public ActivitySettings.Reward getReward() {
            return reward;
        }
    }

    /** Progress of one player, persisted by the periodic checkpoint and on a clean quit. */
    final class Progress {
        private final UUID playerId;
        private final long guildId;
        private final LocalDate day;
        private final int settledTiers;
        private final long accumulatedMillis;

        public Progress(UUID playerId, long guildId, LocalDate day, int settledTiers, long accumulatedMillis) {
            this.playerId = playerId;
            this.guildId = guildId;
            this.day = day;
            this.settledTiers = Math.max(0, settledTiers);
            this.accumulatedMillis = Math.max(0L, accumulatedMillis);
        }

        public UUID getPlayerId() {
            return playerId;
        }

        public long getGuildId() {
            return guildId;
        }

        public LocalDate getDay() {
            return day;
        }

        public int getSettledTiers() {
            return settledTiers;
        }

        public long getAccumulatedMillis() {
            return accumulatedMillis;
        }
    }

    /** Dispatch state of one recorded external reward item. */
    enum RewardStatus { PENDING, RUNNING, SUCCEEDED, FAILED, NEEDS_RECONCILIATION }

    /** One recorded item of a day report. */
    final class RewardLine {
        private final int tier;
        private final String rewardId;
        private final ActivitySettings.RewardType type;
        private final long amount;
        private final RewardStatus status;
        private final String detail;

        public RewardLine(int tier, String rewardId, ActivitySettings.RewardType type, long amount,
                          RewardStatus status, String detail) {
            this.tier = tier;
            this.rewardId = rewardId;
            this.type = type;
            this.amount = amount;
            this.status = status;
            this.detail = detail == null ? "" : detail;
        }

        public int getTier() {
            return tier;
        }

        public String getRewardId() {
            return rewardId;
        }

        public ActivitySettings.RewardType getType() {
            return type;
        }

        public long getAmount() {
            return amount;
        }

        public RewardStatus getStatus() {
            return status;
        }

        public String getDetail() {
            return detail;
        }
    }

    /** Stored day report: tier count, duration and every recorded item with its dispatch state. */
    final class DayReport {
        private final int settledTiers;
        private final long accumulatedMillis;
        private final List<RewardLine> lines;

        public DayReport(int settledTiers, long accumulatedMillis, List<RewardLine> lines) {
            this.settledTiers = Math.max(0, settledTiers);
            this.accumulatedMillis = Math.max(0L, accumulatedMillis);
            this.lines = lines == null ? Collections.<RewardLine>emptyList()
                    : Collections.unmodifiableList(new ArrayList<RewardLine>(lines));
        }

        public static DayReport empty() {
            return new DayReport(0, 0L, Collections.<RewardLine>emptyList());
        }

        public int getSettledTiers() {
            return settledTiers;
        }

        public long getAccumulatedMillis() {
            return accumulatedMillis;
        }

        public List<RewardLine> getLines() {
            return lines;
        }

        /** Items that still wait for an external action or for a manual reconciliation. */
        public List<RewardLine> getOutstanding() {
            List<RewardLine> outstanding = new ArrayList<RewardLine>();
            for (RewardLine line : lines) {
                if (line.getStatus() == RewardStatus.PENDING || line.getStatus() == RewardStatus.RUNNING
                        || line.getStatus() == RewardStatus.FAILED
                        || line.getStatus() == RewardStatus.NEEDS_RECONCILIATION) {
                    outstanding.add(line);
                }
            }
            return outstanding;
        }
    }

    /** Outcome of one external reward item. */
    final class RewardOutcome {
        private final String recordId;
        private final RewardStatus status;
        private final String detail;

        public RewardOutcome(String recordId, RewardStatus status, String detail) {
            this.recordId = recordId;
            this.status = status;
            this.detail = detail == null ? "" : detail;
        }

        public String getRecordId() {
            return recordId;
        }

        public RewardStatus getStatus() {
            return status;
        }

        public String getDetail() {
            return detail;
        }
    }
}

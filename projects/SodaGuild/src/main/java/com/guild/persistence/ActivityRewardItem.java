package com.guild.persistence;

import java.time.LocalDate;
import java.util.UUID;

/** One persisted external reward item, including its reconciliation state. */
public final class ActivityRewardItem {
    private final long itemId;
    private final long settlementId;
    private final int itemIndex;
    private final ActivityRewardType type;
    private final UUID playerId;
    private final long guildId;
    private final LocalDate activityDate;
    private final int tierIndex;
    private final Long amount;
    private final String rewardId;
    private final String policySignature;
    private final String recordId;
    private final ActivityRewardState state;
    private final int attempts;
    private final String detail;
    private final long createdAt;
    private final long updatedAt;

    public ActivityRewardItem(long itemId, long settlementId, int itemIndex, ActivityRewardType type, UUID playerId,
                              long guildId, LocalDate activityDate, int tierIndex, Long amount, String rewardId,
                              String policySignature, String recordId, ActivityRewardState state, int attempts,
                              String detail, long createdAt, long updatedAt) {
        if (type == null) { throw new NullPointerException("type"); }
        if (state == null) { throw new NullPointerException("state"); }
        if (playerId == null) { throw new NullPointerException("playerId"); }
        if (activityDate == null) { throw new NullPointerException("activityDate"); }
        if (rewardId == null) { throw new NullPointerException("rewardId"); }
        if (recordId == null) { throw new NullPointerException("recordId"); }
        this.itemId = itemId;
        this.settlementId = settlementId;
        this.itemIndex = itemIndex;
        this.type = type;
        this.playerId = playerId;
        this.guildId = guildId;
        this.activityDate = activityDate;
        this.tierIndex = tierIndex;
        this.amount = amount;
        this.rewardId = rewardId;
        this.policySignature = policySignature;
        this.recordId = recordId;
        this.state = state;
        this.attempts = attempts;
        this.detail = detail;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public long getItemId() { return itemId; }
    public long getSettlementId() { return settlementId; }
    public int getItemIndex() { return itemIndex; }
    public ActivityRewardType getType() { return type; }
    public UUID getPlayerId() { return playerId; }
    public long getGuildId() { return guildId; }
    public LocalDate getActivityDate() { return activityDate; }
    public String getActivityDateText() { return activityDate.toString(); }
    public int getTierIndex() { return tierIndex; }
    /** Configured amount, or null for item types that carry no numeric amount. */
    public Long getAmount() { return amount; }
    /** Stable id of the reward item inside its tier; part of the ledger idempotency key. */
    public String getRewardId() { return rewardId; }
    /** Fingerprint of the approved policy of this item at settlement time. */
    public String getPolicySignature() { return policySignature; }
    /** Stable ledger record id used when the dispatch outcome is written back. */
    public String getRecordId() { return recordId; }
    public ActivityRewardState getState() { return state; }
    public int getAttempts() { return attempts; }
    public String getDetail() { return detail; }
    public long getCreatedAt() { return createdAt; }
    public long getUpdatedAt() { return updatedAt; }
}

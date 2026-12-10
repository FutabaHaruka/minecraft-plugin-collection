package com.guild.persistence;

import java.time.LocalDate;
import java.util.UUID;

/** One applied tier settlement, read back for reporting and for post-commit confirmation. */
public final class ActivitySettledTier {
    private final long settlementId;
    private final UUID playerId;
    private final LocalDate activityDate;
    private final int tierIndex;
    private final long guildId;
    private final long guildExperience;
    private final long createdAt;

    public ActivitySettledTier(long settlementId, UUID playerId, LocalDate activityDate, int tierIndex, long guildId,
                               long guildExperience, long createdAt) {
        if (playerId == null) { throw new NullPointerException("playerId"); }
        if (activityDate == null) { throw new NullPointerException("activityDate"); }
        this.settlementId = settlementId;
        this.playerId = playerId;
        this.activityDate = activityDate;
        this.tierIndex = tierIndex;
        this.guildId = guildId;
        this.guildExperience = guildExperience;
        this.createdAt = createdAt;
    }

    public long getSettlementId() { return settlementId; }
    public UUID getPlayerId() { return playerId; }
    public LocalDate getActivityDate() { return activityDate; }
    public int getTierIndex() { return tierIndex; }
    public long getGuildId() { return guildId; }
    /** Guild experience this tier granted; the value applied inside the settlement transaction. */
    public long getGuildExperience() { return guildExperience; }
    public long getCreatedAt() { return createdAt; }
}

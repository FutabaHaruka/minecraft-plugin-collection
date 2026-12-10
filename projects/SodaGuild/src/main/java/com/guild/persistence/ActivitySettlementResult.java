package com.guild.persistence;

import com.guild.core.Guild;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Outcome of one settlement attempt.
 *
 * <p>Only {@link Status#APPLIED} performed writes. Every other status left the database untouched, so a
 * caller can safely retry after a transient condition without duplicating guild experience.</p>
 */
public final class ActivitySettlementResult {
    public enum Status {
        /** Guild experience, member contribution, the settlement row and pending items committed together. */
        APPLIED,
        /** This player/date/tier is already settled; nothing was written. */
        ALREADY_SETTLED,
        /** The player is no longer in the requesting guild; the old guild was not credited and no quota was used. */
        GUILD_MISMATCH,
        /** The configured daily tier limit does not allow this tier. */
        CAP_REACHED,
        /** No checkpoint, or the checkpoint has not accumulated enough online time for this tier. */
        NOT_READY
    }

    private final Status status;
    private final int tierIndex;
    private final int settledTiers;
    private final long guildId;
    private final long appliedGuildExperience;
    private final long settlementId;
    private final List<ActivityRewardItem> rewardItems;
    private final Guild guild;

    private ActivitySettlementResult(Status status, int tierIndex, int settledTiers, long guildId,
                                     long appliedGuildExperience, long settlementId,
                                     List<ActivityRewardItem> rewardItems, Guild guild) {
        this.status = status;
        this.tierIndex = tierIndex;
        this.settledTiers = settledTiers;
        this.guildId = guildId;
        this.appliedGuildExperience = appliedGuildExperience;
        this.settlementId = settlementId;
        this.rewardItems = Collections.unmodifiableList(new ArrayList<ActivityRewardItem>(rewardItems));
        this.guild = guild;
    }

    static ActivitySettlementResult notApplied(Status status, int tierIndex, int settledTiers, long guildId) {
        return new ActivitySettlementResult(status, tierIndex, settledTiers, guildId, 0L, 0L,
                Collections.<ActivityRewardItem>emptyList(), null);
    }

    static ActivitySettlementResult applied(int tierIndex, int settledTiers, long guildId, long guildExperience,
                                            long settlementId, List<ActivityRewardItem> rewardItems, Guild guild) {
        return new ActivitySettlementResult(Status.APPLIED, tierIndex, settledTiers, guildId, guildExperience,
                settlementId, rewardItems, guild);
    }

    ActivitySettlementResult withGuild(Guild value) {
        return new ActivitySettlementResult(status, tierIndex, settledTiers, guildId, appliedGuildExperience,
                settlementId, rewardItems, value);
    }

    public Status getStatus() { return status; }
    public boolean isApplied() { return status == Status.APPLIED; }
    public int getTierIndex() { return tierIndex; }
    /** Authoritative settled tier count of the day after this attempt. */
    public int getSettledTiers() { return settledTiers; }
    public long getGuildId() { return guildId; }
    public long getAppliedGuildExperience() { return appliedGuildExperience; }
    /** Settlement row id, or 0 when nothing was written. */
    public long getSettlementId() { return settlementId; }
    /** Newly persisted pending external items, in configured order; empty for a no-op result. */
    public List<ActivityRewardItem> getRewardItems() { return rewardItems; }
    /**
     * Guild aggregate reloaded after the settlement committed, for publishing to the Bukkit cache, or
     * null when nothing was written or the guild no longer exists.
     */
    public Guild getGuild() { return guild; }
}

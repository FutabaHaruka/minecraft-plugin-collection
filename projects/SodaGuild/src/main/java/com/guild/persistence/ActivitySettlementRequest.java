package com.guild.persistence;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * One request to settle a single guild-online tier for one player.
 *
 * <p>Everything the transaction must verify is carried explicitly, so a stale or incorrect caller can
 * never settle a tier the player has not earned, in a guild the player has already left, or beyond the
 * configured daily tier limit.</p>
 */
public final class ActivitySettlementRequest {
    private final UUID playerId;
    private final LocalDate activityDate;
    private final int tierIndex;
    private final long guildId;
    private final long guildExperience;
    private final long intervalMillis;
    private final long accumulatedMillis;
    private final int dailyTierLimit;
    private final List<ActivityRewardSpec> rewardSpecs;

    private ActivitySettlementRequest(Builder builder) {
        if (builder.playerId == null) { throw new NullPointerException("playerId"); }
        if (builder.activityDate == null) { throw new NullPointerException("activityDate"); }
        if (builder.guildId <= 0L) { throw new IllegalArgumentException("guildId must be positive"); }
        if (builder.tierIndex < 1) { throw new IllegalArgumentException("tierIndex must be at least 1"); }
        if (builder.dailyTierLimit < 0) { throw new IllegalArgumentException("dailyTierLimit must not be negative"); }
        if (builder.guildExperience < 0L) { throw new IllegalArgumentException("guildExperience must not be negative"); }
        if (builder.intervalMillis < 0L) {
            throw new IllegalArgumentException("intervalMillis must not be negative");
        }
        if (builder.accumulatedMillis < 0L) {
            throw new IllegalArgumentException("accumulatedMillis must not be negative");
        }
        this.playerId = builder.playerId;
        this.activityDate = builder.activityDate;
        this.tierIndex = builder.tierIndex;
        this.guildId = builder.guildId;
        this.guildExperience = builder.guildExperience;
        this.intervalMillis = builder.intervalMillis;
        this.accumulatedMillis = builder.accumulatedMillis;
        this.dailyTierLimit = builder.dailyTierLimit;
        this.rewardSpecs = Collections.unmodifiableList(new ArrayList<ActivityRewardSpec>(builder.rewardSpecs));
    }

    public static Builder builder(UUID playerId, LocalDate activityDate, int tierIndex, long guildId) {
        return new Builder(playerId, activityDate, tierIndex, guildId);
    }

    public UUID getPlayerId() { return playerId; }
    public LocalDate getActivityDate() { return activityDate; }
    public String getActivityDateText() { return activityDate.toString(); }
    public int getTierIndex() { return tierIndex; }
    public long getGuildId() { return guildId; }
    /** Guild experience to add for this tier; applied atomically with the member contribution. */
    public long getGuildExperience() { return guildExperience; }
    /** Online time this tier requires; the stored checkpoint must already cover it. */
    public long getIntervalMillis() { return intervalMillis; }
    /** Authoritative total online time of the day, stored with the settled tier. */
    public long getAccumulatedMillis() { return accumulatedMillis; }
    public int getDailyTierLimit() { return dailyTierLimit; }
    public List<ActivityRewardSpec> getRewardSpecs() { return rewardSpecs; }

    public static final class Builder {
        private final UUID playerId;
        private final LocalDate activityDate;
        private final int tierIndex;
        private final long guildId;
        private long guildExperience;
        private long intervalMillis;
        private long accumulatedMillis;
        private int dailyTierLimit = Integer.MAX_VALUE;
        private final List<ActivityRewardSpec> rewardSpecs = new ArrayList<ActivityRewardSpec>();

        private Builder(UUID playerId, LocalDate activityDate, int tierIndex, long guildId) {
            this.playerId = playerId;
            this.activityDate = activityDate;
            this.tierIndex = tierIndex;
            this.guildId = guildId;
        }

        public Builder guildExperience(long value) {
            this.guildExperience = value;
            return this;
        }

        public Builder intervalMillis(long value) {
            this.intervalMillis = value;
            return this;
        }

        public Builder accumulatedMillis(long value) {
            this.accumulatedMillis = value;
            return this;
        }

        public Builder dailyTierLimit(int value) {
            this.dailyTierLimit = value;
            return this;
        }

        public Builder reward(ActivityRewardSpec spec) {
            if (spec == null) { throw new NullPointerException("spec"); }
            this.rewardSpecs.add(spec);
            return this;
        }

        public ActivitySettlementRequest build() {
            return new ActivitySettlementRequest(this);
        }
    }
}

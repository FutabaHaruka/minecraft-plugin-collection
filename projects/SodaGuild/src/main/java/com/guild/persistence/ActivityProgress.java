package com.guild.persistence;

import java.time.LocalDate;
import java.util.UUID;

/**
 * One player's guild-online progress inside a single server-time-zone day.
 *
 * <p>The identity is {@code player UUID + activity date}. {@code guildId} is the guild the still
 * unsettled time belongs to, so a guild change resets {@code accumulatedMillis} but never the already
 * settled {@code settledTiers} count.</p>
 */
public final class ActivityProgress {
    private final UUID playerId;
    private final LocalDate activityDate;
    private final long guildId;
    private final long accumulatedMillis;
    private final int settledTiers;
    private final long updatedAt;

    public ActivityProgress(UUID playerId, LocalDate activityDate, long guildId, long accumulatedMillis,
                            int settledTiers, long updatedAt) {
        if (playerId == null) { throw new NullPointerException("playerId"); }
        if (activityDate == null) { throw new NullPointerException("activityDate"); }
        if (guildId <= 0L) { throw new IllegalArgumentException("guildId must be positive"); }
        if (accumulatedMillis < 0L) { throw new IllegalArgumentException("accumulatedMillis must not be negative"); }
        if (settledTiers < 0) { throw new IllegalArgumentException("settledTiers must not be negative"); }
        this.playerId = playerId;
        this.activityDate = activityDate;
        this.guildId = guildId;
        this.accumulatedMillis = accumulatedMillis;
        this.settledTiers = settledTiers;
        this.updatedAt = Math.max(0L, updatedAt);
    }

    public UUID getPlayerId() { return playerId; }
    public LocalDate getActivityDate() { return activityDate; }
    public String getActivityDateText() { return activityDate.toString(); }
    public long getGuildId() { return guildId; }
    public long getAccumulatedMillis() { return accumulatedMillis; }
    public int getSettledTiers() { return settledTiers; }
    public long getUpdatedAt() { return updatedAt; }

    /** Adds tracked online time to this checkpoint without touching the settled tier count. */
    public ActivityProgress plusOnlineMillis(long millis, long now) {
        if (millis < 0L || millis > Long.MAX_VALUE - accumulatedMillis) {
            throw new IllegalArgumentException("invalid online-time increment");
        }
        return new ActivityProgress(playerId, activityDate, guildId, accumulatedMillis + millis, settledTiers, now);
    }

    /** Rebinds the unsettled time to another guild and drops the unfilled remainder of the old guild. */
    public ActivityProgress movedToGuild(long newGuildId, long now) {
        return new ActivityProgress(playerId, activityDate, newGuildId, 0L, settledTiers, now);
    }

    public ActivityProgress withSettledTiers(int tiers, long now) {
        return new ActivityProgress(playerId, activityDate, guildId, accumulatedMillis, tiers, now);
    }
}

package com.guild.persistence;

import java.util.UUID;

/** Persisted player notification preferences. */
public final class PlayerSettings {
    private final UUID playerId;
    private final boolean guildInvites;
    private final boolean joinNotifications;

    public PlayerSettings(UUID playerId, boolean guildInvites, boolean joinNotifications) {
        if (playerId == null) { throw new NullPointerException("playerId"); }
        this.playerId = playerId;
        this.guildInvites = guildInvites;
        this.joinNotifications = joinNotifications;
    }
    public UUID getPlayerId() { return playerId; }
    public boolean isGuildInvites() { return guildInvites; }
    public boolean isJoinNotifications() { return joinNotifications; }
    public PlayerSettings withGuildInvites(boolean value) { return new PlayerSettings(playerId, value, joinNotifications); }
    public PlayerSettings withJoinNotifications(boolean value) { return new PlayerSettings(playerId, guildInvites, value); }
}

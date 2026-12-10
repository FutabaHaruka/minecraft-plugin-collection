package com.guild.api.event;

import com.guild.api.GuildData;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

public final class GuildKickEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final GuildData guild;
    private final UUID playerId;
    private final UUID actorId;
    public GuildKickEvent(GuildData guild, UUID playerId, UUID actorId) { this.guild = guild; this.playerId = playerId; this.actorId = actorId; }
    public GuildData getGuild() { return guild; }
    public UUID getPlayerId() { return playerId; }
    public UUID getActorId() { return actorId; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}

package com.guild.api.event;

import com.guild.api.GuildData;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

public final class GuildLeaveEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final GuildData guild;
    private final UUID playerId;
    public GuildLeaveEvent(GuildData guild, UUID playerId) { this.guild = guild; this.playerId = playerId; }
    public GuildData getGuild() { return guild; }
    public UUID getPlayerId() { return playerId; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}

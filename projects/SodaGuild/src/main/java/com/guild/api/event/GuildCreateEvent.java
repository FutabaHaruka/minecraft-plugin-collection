package com.guild.api.event;

import com.guild.api.GuildData;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

public final class GuildCreateEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final GuildData guild;
    private final UUID ownerId;
    public GuildCreateEvent(GuildData guild, UUID ownerId) { this.guild = guild; this.ownerId = ownerId; }
    public GuildData getGuild() { return guild; }
    public UUID getOwnerId() { return ownerId; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}

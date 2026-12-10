package com.guild.api.event;

import com.guild.api.GuildData;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

public final class GuildUpgradeEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final GuildData guild;
    private final UUID actorId;
    public GuildUpgradeEvent(GuildData guild, UUID actorId) { this.guild = guild; this.actorId = actorId; }
    public GuildData getGuild() { return guild; }
    public UUID getActorId() { return actorId; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}

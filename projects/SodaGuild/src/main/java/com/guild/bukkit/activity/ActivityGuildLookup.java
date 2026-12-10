package com.guild.bukkit.activity;

import java.util.UUID;

/**
 * The non-Bukkit view of the guild model the activity runtime needs.
 *
 * <p>Keeping this narrow lets the runtime stay free of Bukkit types, so the scheduling and quota
 * rules are unit testable without a server.
 */
public interface ActivityGuildLookup {
    /** The guild the player currently belongs to, or {@code 0} when the player has no guild. */
    long guildOf(UUID playerId);

    /**
     * Whether the player is online right now. Time may only accrue for an online member, so a
     * member added to a guild by an administrator while offline must not start the clock.
     */
    boolean isOnline(UUID playerId);

    /** Every player currently online, used once at startup to adopt existing members. */
    java.util.Collection<UUID> onlinePlayers();
}

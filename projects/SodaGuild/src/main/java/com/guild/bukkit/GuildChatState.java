package com.guild.bukkit;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Main-thread state for players who route normal chat to their guild. */
public final class GuildChatState {
    private final Set<UUID> guildChat = new HashSet<UUID>();
    private final Set<UUID> officerChat = new HashSet<UUID>();

    public boolean toggleGuild(UUID playerId) {
        officerChat.remove(playerId);
        return toggle(guildChat, playerId);
    }

    public boolean toggleOfficer(UUID playerId) {
        guildChat.remove(playerId);
        return toggle(officerChat, playerId);
    }

    public boolean isGuildChat(UUID playerId) { return guildChat.contains(playerId); }
    public boolean isOfficerChat(UUID playerId) { return officerChat.contains(playerId); }
    public void clear(UUID playerId) { guildChat.remove(playerId); officerChat.remove(playerId); }

    private boolean toggle(Set<UUID> state, UUID playerId) {
        if (!state.add(playerId)) {
            state.remove(playerId);
            return false;
        }
        return true;
    }
}

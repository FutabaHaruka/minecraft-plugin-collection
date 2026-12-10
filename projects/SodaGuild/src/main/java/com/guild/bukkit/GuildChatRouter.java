package com.guild.bukkit;

import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.GuildView;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Delivers guild chat on the Bukkit primary thread. */
public final class GuildChatRouter {
    private final BukkitGuildService service;
    private final MessageService messages;
    private final GuildFeatures features;

    public GuildChatRouter(BukkitGuildService service, MessageService messages, GuildFeatures features) {
        this.service = service;
        this.messages = messages;
        this.features = features;
    }

    public boolean send(Player sender, String text, boolean officersOnly) {
        if (!features.isChatEnabled()) {
            messages.send(sender, "error.feature-disabled");
            return false;
        }
        GuildView guild = service.findByMember(sender.getUniqueId()).orElse(null);
        if (guild == null) {
            messages.send(sender, "error.no-guild");
            return false;
        }
        GuildView.MemberView senderMember = guild.getMember(sender.getUniqueId());
        if (senderMember == null || senderMember.isMuted()) {
            messages.send(sender, "error.no-permission");
            return false;
        }
        String key = officersOnly ? "chat.officer-format" : "chat.format";
        String line = messages.get(key, guild.getName(), sender.getName(), text);
        for (GuildView.MemberView member : guild.getMembers()) {
            if (officersOnly && member.getRoleLevel() < 1) {
                continue;
            }
            Player recipient = Bukkit.getPlayer(member.getPlayerId());
            if (recipient != null && recipient.isOnline()) {
                recipient.sendMessage(line);
            }
        }
        return true;
    }
}

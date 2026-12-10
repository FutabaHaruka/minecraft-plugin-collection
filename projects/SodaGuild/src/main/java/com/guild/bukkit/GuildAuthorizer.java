package com.guild.bukkit;

import com.guild.bukkit.service.BukkitGuildService;
import com.guild.core.GuildPermissionKey;
import com.guild.core.GuildRole;
import org.bukkit.entity.Player;

import java.util.UUID;

/** One authorization policy for Bukkit overrides and guild-internal delegated roles. */
public final class GuildAuthorizer {
    private final BukkitGuildService service;

    public GuildAuthorizer(BukkitGuildService service) {
        this.service = service;
    }

    public boolean can(Player player, long guildId, GuildPermissionKey permission) {
        return player.hasPermission("guild.admin")
                || player.hasPermission(bukkitPermission(permission))
                || service.hasGuildPermission(player.getUniqueId(), guildId, permission);
    }

    public boolean require(Player player, long guildId, GuildPermissionKey permission, MessageService messages) {
        if (can(player, guildId, permission)) {
            return true;
        }
        messages.send(player, "error.no-permission");
        return false;
    }

    /** Checks target membership and rank, preserving the explicit Bukkit override. */
    public boolean canManage(Player player, long guildId, UUID targetId) {
        return canManage(player, guildId, targetId, GuildPermissionKey.MEMBER_MANAGE);
    }

    public boolean canKick(Player player, long guildId, UUID targetId) {
        return canManage(player, guildId, targetId, GuildPermissionKey.KICK);
    }

    private boolean canManage(Player player, long guildId, UUID targetId, GuildPermissionKey permission) {
        if (targetId == null || !service.findById(guildId).filter(guild -> guild.getMember(targetId) != null).isPresent()) {
            return false;
        }
        if (hasMemberManagementOverride(player)) {
            return true;
        }
        if (!service.hasGuildPermission(player.getUniqueId(), guildId, permission)) {
            return false;
        }
        GuildRole actor = service.getMemberRole(guildId, player.getUniqueId());
        GuildRole target = service.getMemberRole(guildId, targetId);
        return actor.canManage(target);
    }

    public boolean canSetRole(Player player, long guildId, UUID targetId, GuildRole newRole) {
        return newRole != null && newRole != GuildRole.OWNER
                && canManage(player, guildId, targetId)
                && (hasMemberManagementOverride(player) || service.getMemberRole(guildId, player.getUniqueId()).isHigherThan(newRole));
    }

    private boolean hasMemberManagementOverride(Player player) {
        return player.hasPermission("guild.admin") || player.hasPermission("guild.member.manage");
    }

    private String bukkitPermission(GuildPermissionKey permission) {
        switch (permission) {
            case RENAME: return "guild.rename";
            case TAG_EDIT: return "guild.tag.edit";
            case TITLE_EDIT: return "guild.title.edit";
            case TITLE_COLOR: return "guild.title.color";
            case INVITE:
            case KICK:
            case MEMBER_MANAGE: return "guild.member.manage";
            case ADMIN: return "guild.admin";
            default: throw new IllegalArgumentException("Unknown guild permission: " + permission);
        }
    }
}

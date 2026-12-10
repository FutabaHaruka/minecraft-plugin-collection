package com.guild.bukkit.listener;

import com.guild.bukkit.GuildChatState;
import com.guild.bukkit.GuildFeatures;
import com.guild.bukkit.MessageService;
import com.guild.bukkit.service.AsyncGuildOperations;
import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.GuildView;
import com.guild.bukkit.service.GuildBuffService;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Synchronous player hooks. Bukkit entities and configuration are only read on
 * the primary thread; experience persistence is delegated to AsyncGuildOperations.
 */
public final class GuildPlayerListener implements Listener {
    private final GuildChatState chatState;
    private final JavaPlugin plugin;
    private final AsyncGuildOperations operations;
    private final GuildBuffService buffs;
    private final BukkitGuildService service;
    private final MessageService messages;
    private final GuildFeatures features;
    private final com.guild.bukkit.activity.ActivityRuntime activity;

    public GuildPlayerListener(JavaPlugin plugin, GuildChatState chatState, AsyncGuildOperations operations, GuildBuffService buffs,
                               BukkitGuildService service, MessageService messages, GuildFeatures features,
                               com.guild.bukkit.activity.ActivityRuntime activity) {
        if (plugin == null || chatState == null || operations == null) {
            throw new NullPointerException("plugin, chatState and operations are required");
        }
        this.plugin = plugin;
        this.chatState = chatState;
        this.operations = operations;
        this.buffs = buffs;
        this.service = service;
        this.messages = messages;
        this.features = features;
        this.activity = activity;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (activity != null) activity.onPlayerJoin(event.getPlayer().getUniqueId());
        if (buffs != null) {
            buffs.onJoin(event.getPlayer());
        }
        notifyGuild(event.getPlayer(), true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (activity != null) activity.onPlayerQuit(event.getPlayer().getUniqueId());
        notifyGuild(event.getPlayer(), false);
        chatState.clear(event.getPlayer().getUniqueId());
        if (buffs != null) {
            buffs.onQuit(event.getPlayer().getUniqueId());
        }
    }

    /** Death clears potion effects, so no deadline is kept until the player respawns. */
    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (buffs != null) {
            buffs.onDeath(event.getEntity());
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        if (buffs != null) {
            buffs.onRespawn(event.getPlayer());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityDeath(EntityDeathEvent event) {
        if (!experienceEnabled()) {
            return;
        }
        Player killer = event.getEntity().getKiller();
        if (killer == null) {
            return;
        }
        ExperienceSettings settings = ExperienceSettings.from(plugin.getConfig());
        grant(killer, event.getEntity() instanceof Player ? settings.getPlayerKill() : settings.getMonsterKill());
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (experienceEnabled()) {
            grant(event.getPlayer(), ExperienceSettings.from(plugin.getConfig()).getBlockBreak());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (experienceEnabled()) {
            grant(event.getPlayer(), ExperienceSettings.from(plugin.getConfig()).getBlockPlace());
        }
    }

    private void notifyGuild(final Player subject, final boolean joined) {
        if (subject == null || service == null || messages == null || features == null || !features.isNotificationEnabled()) {
            return;
        }
        GuildView guild = service.findByMember(subject.getUniqueId()).orElse(null);
        if (guild == null) {
            return;
        }
        final java.util.List<java.util.UUID> members = new java.util.ArrayList<java.util.UUID>();
        for (GuildView.MemberView member : guild.getMembers()) {
            if (!member.getPlayerId().equals(subject.getUniqueId())) {
                members.add(member.getPlayerId());
            }
        }
        operations.notificationRecipients(members).whenComplete((recipients, failure) -> {
            if (failure != null || recipients == null) {
                if (failure != null) plugin.getLogger().warning("无法读取公会通知设置: " + failure.getMessage());
                return;
            }
            String key = joined ? "guild.member-online" : "guild.member-offline";
            for (java.util.UUID playerId : recipients) {
                Player recipient = plugin.getServer().getPlayer(playerId);
                if (recipient != null && recipient.isOnline()) {
                    messages.send(recipient, key, subject.getName());
                }
            }
        });
    }

    private boolean experienceEnabled() {
        return plugin != null && operations != null && plugin.getConfig().getBoolean("features.experience-enabled", true);
    }

    private void grant(Player player, long amount) {
        if (amount > 0L && player != null && player.isOnline()) {
            operations.addExperience(player.getUniqueId(), amount);
        }
    }
}

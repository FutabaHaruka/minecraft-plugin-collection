package com.guild.bukkit.listener;

import com.guild.bukkit.GuildChatRouter;
import com.guild.bukkit.GuildChatState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Async chat is only captured here; every service and Bukkit interaction runs in runTask. */
public final class GuildChatListener implements Listener {
    private final JavaPlugin plugin;
    private final GuildChatState state;
    private final GuildChatRouter router;

    public GuildChatListener(JavaPlugin plugin, GuildChatState state, GuildChatRouter router) {
        this.plugin = plugin;
        this.state = state;
        this.router = router;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        // Feature checks run in GuildChatRouter on the primary thread below; this
        // async event handler must not read Bukkit configuration.
        final Player player = event.getPlayer();
        final boolean officers = state.isOfficerChat(player.getUniqueId());
        if (!officers && !state.isGuildChat(player.getUniqueId())) {
            return;
        }
        final String message = event.getMessage();
        event.setCancelled(true);
        plugin.getServer().getScheduler().runTask(plugin, new Runnable() {
            @Override
            public void run() {
                if (player.isOnline()) {
                    router.send(player, message, officers);
                }
            }
        });
    }
}

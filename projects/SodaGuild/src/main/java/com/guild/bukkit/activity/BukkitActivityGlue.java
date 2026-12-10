package com.guild.bukkit.activity;

import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.EconomyGateway;
import com.guild.bukkit.service.GuildView;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * The Bukkit and Vault side of the activity module.
 *
 * <p>Everything the runtime needs that is server specific lives here, so the runtime itself stays
 * free of Bukkit types: the scheduler, the guild lookup, the external reward actions and the player
 * notices. {@link #create} is the single wiring entry point used by the plugin.
 */
public final class BukkitActivityGlue {
    private BukkitActivityGlue() {
    }

    /**
     * Reads {@code activity.guild-online} from the plugin configuration.
     *
     * <p>Only an explicit entry in the server's own file counts: {@code contains(path, true)} skips
     * the jar's default layer, so an existing installation that never configured this section stays
     * disabled even if a later jar ships a different default.
     *
     * <p>The gold reference is taken from the existing purchase settings so the equivalent mode
     * always follows the documented reference price.
     *
     * @throws IllegalArgumentException when the section is invalid; the caller keeps the previous
     *                                  settings in that case
     */
    public static ActivitySettings readSettings(ConfigurationSection config) {
        if (config == null || !config.contains("activity.guild-online", true)) {
            return ActivitySettings.disabled();
        }
        ConfigurationSection activity = config.getConfigurationSection("activity.guild-online");
        if (activity == null) {
            throw new IllegalArgumentException("activity.guild-online 必须为配置节");
        }
        long referenceGold = config.getLong("guild.experience-cost", 5000L);
        long referenceAmount = config.getLong("guild.experience-amount", 50L);
        return ActivitySettings.fromConfig(activity, referenceGold, referenceAmount);
    }

    /**
     * Builds the activity runtime for this server.
     *
     * @param guilds  the committed guild cache, read only
     * @param economy the optional Vault gateway; a missing or unavailable economy only keeps the
     *                money rewards pending
     * @param ledger  the persistence implementation of {@link ActivityLedgerPort}
     */
    public static ActivityRuntime create(JavaPlugin plugin, BukkitGuildService guilds, EconomyGateway economy,
                                         ActivitySettings settings, ActivityLedgerPort ledger) {
        if (plugin == null || guilds == null || ledger == null) {
            throw new NullPointerException("plugin, guilds and ledger are required");
        }
        ActivityExternalActions actions = new BukkitActions(economy);
        Executor primaryThread = task -> plugin.getServer().getScheduler().runTask(plugin, task);
        ActivityRewardDispatcher dispatcher = new ActivityRewardDispatcher(actions, ledger, primaryThread,
                plugin.getLogger());
        return new ActivityRuntime(settings, new BukkitScheduler(plugin), ledger, new ServiceGuildLookup(guilds),
                dispatcher, new ChatNotifier(), primaryThread, ActivityRuntime.SYSTEM_TIME, plugin.getLogger());
    }

    /** One cancellable task armed for the nearest deadline. */
    private static final class BukkitScheduler implements ActivityScheduler {
        private static final long MILLIS_PER_TICK = 50L;
        private final JavaPlugin plugin;

        private BukkitScheduler(JavaPlugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public Handle schedule(long delayMillis, Runnable task) {
            long ticks = (Math.max(0L, delayMillis) + MILLIS_PER_TICK - 1L) / MILLIS_PER_TICK;
            final BukkitTask armed = plugin.getServer().getScheduler()
                    .runTaskLater(plugin, task, Math.max(1L, ticks));
            return new Handle() {
                @Override public void cancel() {
                    armed.cancel();
                }
            };
        }
    }

    /** Reads the committed guild cache; never mutates it. */
    private static final class ServiceGuildLookup implements ActivityGuildLookup {
        private final BukkitGuildService guilds;

        private ServiceGuildLookup(BukkitGuildService guilds) {
            this.guilds = guilds;
        }

        @Override
        public long guildOf(UUID playerId) {
            if (playerId == null) {
                return 0L;
            }
            GuildView guild = guilds.findByMember(playerId).orElse(null);
            return guild == null ? 0L : guild.getId();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            if (playerId == null) {
                return false;
            }
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline();
        }

        @Override
        public Collection<UUID> onlinePlayers() {
            List<UUID> online = new ArrayList<UUID>();
            for (Player player : Bukkit.getOnlinePlayers()) {
                online.add(player.getUniqueId());
            }
            return online;
        }
    }

    /** Vault and Bukkit actions for the non-guild-experience reward types. */
    private static final class BukkitActions implements ActivityExternalActions {
        private final EconomyGateway economy;

        private BukkitActions(EconomyGateway economy) {
            this.economy = economy;
        }

        @Override
        public boolean economyAvailable() {
            return economy != null && economy.isAvailable();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            Player player = online(playerId);
            return player != null;
        }

        @Override
        public String playerName(UUID playerId) {
            Player player = online(playerId);
            if (player != null) {
                return player.getName();
            }
            String offlineName = Bukkit.getOfflinePlayer(playerId).getName();
            return offlineName == null ? playerId.toString() : offlineName;
        }

        @Override
        public boolean depositMoney(UUID playerId, long amount) {
            if (economy == null) {
                throw new IllegalStateException("经济系统不可用");
            }
            return economy.deposit(playerId, amount);
        }

        @Override
        public void givePlayerExperience(UUID playerId, int amount) {
            Player player = online(playerId);
            if (player == null) {
                throw new IllegalStateException("玩家不在线");
            }
            player.giveExp(amount);
        }

        @Override
        public boolean runConsoleCommand(String command) {
            return Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
        }

        @Override
        public boolean canRunOperatorCommand(UUID account) {
            Player player = online(account);
            return player != null && player.isOp();
        }

        @Override
        public boolean runOperatorCommand(UUID account, String command) {
            Player player = online(account);
            if (player == null || !player.isOp()) {
                return false;
            }
            return Bukkit.dispatchCommand(player, command);
        }

        private Player online(UUID playerId) {
            if (playerId == null) {
                return null;
            }
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() ? player : null;
        }
    }

    /** Player notices; each tier and the daily limit are announced once by the runtime. */
    private static final class ChatNotifier implements ActivityNotifier {
        @Override
        public void onTierSettled(UUID playerId, int tier, int tiersPerDay, List<String> rewards) {
            StringBuilder granted = new StringBuilder();
            for (String reward : rewards) {
                if (granted.length() > 0) {
                    granted.append("、");
                }
                granted.append(reward);
            }
            send(playerId, "&a公会在线奖励：第 " + tier + "/" + tiersPerDay + " 档已结算（" + granted + "）。");
        }

        @Override
        public void onDailyLimitReached(UUID playerId, int tiersPerDay) {
            send(playerId, "&e今日公会在线奖励已达 " + tiersPerDay + " 档上限，明天 0 点后重新累计。");
        }

        @Override
        public void onRewardsHeld(UUID playerId, int count, String reason) {
            send(playerId, "&e有 " + count + " 项公会在线奖励暂时保留待发（" + reason + "），条件恢复后自动处理。");
        }

        @Override
        public void onRewardsNeedingReconciliation(UUID playerId, String detail) {
            send(playerId, "&c部分公会在线奖励需要管理员核对（" + detail + "），请勿重复领取。");
        }

        private void send(UUID playerId, String message) {
            Player player = playerId == null ? null : Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return;
            }
            player.sendMessage(ChatColor.translateAlternateColorCodes('&', message));
        }
    }
}

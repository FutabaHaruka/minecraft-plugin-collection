package com.guild.bukkit.service;

import com.guild.bukkit.startup.StartupFiles;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;

/**
 * Main-thread-only buff distributor. It never reads Bukkit state from a database
 * callback: GuildBuffService is invoked only by Bukkit events and its sync task.
 */
public final class GuildBuffService {
    private static final long FILE_CHECK_INTERVAL_MILLIS = 5000L;

    private final JavaPlugin plugin;
    private final BukkitGuildService guilds;
    private final Path file;
    private final Executor fileWorker;
    private final Map<UUID, Long> nextGrantAt = new HashMap<UUID, Long>();
    private GuildBuffConfiguration configuration = GuildBuffConfiguration.disabled();
    private BukkitTask task;
    private long lastFileCheck;
    private FileTime observedModified;
    private CompletableFuture<Snapshot> pendingReload;

    public GuildBuffService(JavaPlugin plugin, BukkitGuildService guilds, Path file, Executor fileWorker) {
        this.plugin = plugin;
        this.guilds = guilds;
        this.file = file;
        this.fileWorker = fileWorker;
    }

    public static final class Snapshot {
        private final FileTime modified;
        private final GuildBuffConfiguration configuration;

        private Snapshot(FileTime modified, GuildBuffConfiguration configuration) {
            this.modified = modified;
            this.configuration = configuration;
        }
    }

    public static Snapshot readSnapshot(Path file) throws IOException {
        return new Snapshot(Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS),
                GuildBuffConfiguration.fromYaml(StartupFiles.readYaml(file)));
    }

    /** Starts file watching and grants configured buffs once per eligible interval. */
    public void start(Snapshot initial) {
        requirePrimaryThread();
        if (task != null) return;
        applySnapshot(initial);
        lastFileCheck = System.currentTimeMillis();
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    public void stop() {
        requirePrimaryThread();
        if (task != null) {
            task.cancel();
            task = null;
        }
        pendingReload = null;
        nextGrantAt.clear();
    }

    /** Immediate join grant; the player must still have an explicit configured guild level. */
    public void onJoin(Player player) {
        requirePrimaryThread();
        if (player == null) {
            return;
        }
        nextGrantAt.remove(player.getUniqueId());
        grantIfConfigured(player, System.currentTimeMillis(), true);
    }

    /** Removes only volatile deadlines; offline players never receive a buff. */
    public void onQuit(UUID playerId) {
        requirePrimaryThread();
        if (playerId != null) {
            nextGrantAt.remove(playerId);
        }
    }

    /** Queues a buff.yml reload and publishes the parsed configuration on the primary thread. */
    public void reload() {
        requirePrimaryThread();
        queueReload(null);
    }

    private void queueReload(FileTime lastModified) {
        if (task == null || pendingReload != null) return;
        pendingReload = CompletableFuture.supplyAsync(() -> {
            try {
                if (lastModified != null && lastModified.equals(Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS))) {
                    return null;
                }
                return readSnapshot(file);
            } catch (IOException failure) {
                throw new CompletionException(failure);
            }
        }, fileWorker);
    }

    private void applySnapshot(Snapshot snapshot) {
        if (snapshot == null) return;
        configuration = snapshot.configuration;
        observedModified = snapshot.modified;
        nextGrantAt.clear();
        plugin.getLogger().info("已加载 SodaGuild buff.yml，enabled=" + configuration.isEnabled());
    }

    private void tick() {
        requirePrimaryThread();
        if (pendingReload != null && pendingReload.isDone()) {
            try {
                applySnapshot(pendingReload.join());
            } catch (CompletionException failure) {
                plugin.getLogger().warning("无法加载 buff.yml，保留上一份有效配置。" + failure.getCause().getMessage());
            } finally {
                pendingReload = null;
            }
        }
        long now = System.currentTimeMillis();
        if (now - lastFileCheck >= FILE_CHECK_INTERVAL_MILLIS) {
            lastFileCheck = now;
            queueReload(observedModified);
        }
        if (!configuration.isEnabled()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            grantIfConfigured(player, now, false);
        }
    }

    private void grantIfConfigured(Player player, long now, boolean force) {
        if (!configuration.isEnabled() || player == null || !player.isOnline()) {
            return;
        }
        GuildView guild = guilds.findByMember(player.getUniqueId()).orElse(null);
        if (guild == null) {
            nextGrantAt.remove(player.getUniqueId());
            return;
        }
        GuildBuffConfiguration.Definition definition = configuration.forLevel(guild.getLevel());
        if (definition == null) {
            // Levels never inherit another level's effects: an explicit entry is required.
            nextGrantAt.remove(player.getUniqueId());
            return;
        }
        Long deadline = nextGrantAt.get(player.getUniqueId());
        if (!force && deadline != null && deadline.longValue() > now) {
            return;
        }
        apply(player, guild, definition);
        nextGrantAt.put(player.getUniqueId(), Long.valueOf(safeDeadline(now, definition.getGrantIntervalMillis())));
    }

    private void apply(Player player, GuildView guild, GuildBuffConfiguration.Definition definition) {
        GuildBuffConfiguration.Mode mode = definition.getMode();
        if (mode == GuildBuffConfiguration.Mode.POTION || mode == GuildBuffConfiguration.Mode.BOTH) {
            for (Map.Entry<String, Integer> effect : definition.getEffects().entrySet()) {
                PotionEffectType type = PotionEffectType.getByName(effect.getKey());
                if (type == null) {
                    plugin.getLogger().warning("buff.yml 包含未知药水效果 " + effect.getKey() + "，已跳过。");
                    continue;
                }
                player.addPotionEffect(new PotionEffect(type, definition.getDurationTicks(), effect.getValue(),
                        definition.isAmbient(), definition.hasParticles()), true);
            }
        }
        if (mode == GuildBuffConfiguration.Mode.COMMAND || mode == GuildBuffConfiguration.Mode.BOTH) {
            for (String template : definition.getCommands()) {
                String command = template.replace("%player%", player.getName())
                        .replace("%guild%", guild.getName())
                        .replace("%level%", String.valueOf(guild.getLevel()));
                if (command.startsWith("/")) {
                    command = command.substring(1);
                }
                if (command.length() > 0) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
                }
            }
        }
    }

    private static long safeDeadline(long now, long intervalMillis) {
        return intervalMillis > Long.MAX_VALUE - now ? Long.MAX_VALUE : now + intervalMillis;
    }

    private void requirePrimaryThread() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("GuildBuffService must only run on the Bukkit primary thread");
        }
    }
}

package com.guild.bukkit.service;

import com.guild.bukkit.pixelmon.PixelmonBuffSettings;
import com.guild.bukkit.startup.StartupFiles;
import com.guild.core.Guild;
import com.guild.core.GuildMember;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;

/**
 * Main-thread buff distributor. It never polls: grants are driven by Bukkit events, by committed
 * guild cache changes published through {@link BukkitGuildService.Observer}, and by a single
 * cancellable task armed for the nearest deadline. A database callback is never allowed to touch
 * Bukkit state directly.
 */
public final class GuildBuffService implements BukkitGuildService.Observer {
    /** Upper bound of grants handled by one task run; the remainder is drained by the next tick. */
    private static final int MAX_GRANTS_PER_TICK = 64;
    /** Minimum time a command claim is remembered, so relogs cannot re-run console commands. */
    private static final long MIN_COMMAND_RETENTION_MILLIS = 3600000L;

    private final JavaPlugin plugin;
    private final BukkitGuildService guilds;
    private final Path file;
    private final Executor fileWorker;
    private final BuffDeadlineQueue deadlines = new BuffDeadlineQueue();
    private final CommandThrottle commands = new CommandThrottle();
    /**
     * Committed guild level per member. It is updated in place on the primary thread and read
     * without locking by optional integrations, so it must stay a concurrent map and must never be
     * rebuilt as a whole copy.
     */
    private final Map<UUID, Integer> levels = new ConcurrentHashMap<UUID, Integer>();
    private final Map<UUID, Long> memberGuildIds = new HashMap<UUID, Long>();
    private final Map<Long, Set<UUID>> observedMembers = new HashMap<Long, Set<UUID>>();
    private final Map<Long, Integer> observedLevels = new HashMap<Long, Integer>();
    private GuildBuffConfiguration configuration = GuildBuffConfiguration.disabled();
    private Map<String, PotionEffectType> potionTypes = Collections.emptyMap();
    private Snapshot currentSnapshot;
    private BukkitTask task;
    private long scheduledFor = Long.MAX_VALUE;
    private CompletableFuture<Snapshot> pendingReload;
    private SnapshotListener snapshotListener;
    private boolean snapshotListenerFailing;
    private boolean running;

    public GuildBuffService(JavaPlugin plugin, BukkitGuildService guilds, Path file, Executor fileWorker) {
        if (plugin == null || guilds == null || file == null || fileWorker == null) {
            throw new NullPointerException("plugin, guilds, file and fileWorker are required");
        }
        this.plugin = plugin;
        this.guilds = guilds;
        this.file = file;
        this.fileWorker = fileWorker;
    }

    /** One immutable parse result; a failed read or parse never produces a snapshot. */
    public static final class Snapshot {
        private final GuildBuffConfiguration configuration;
        private final PixelmonBuffSettings pixelmon;

        private Snapshot(GuildBuffConfiguration configuration, PixelmonBuffSettings pixelmon) {
            this.configuration = configuration;
            this.pixelmon = pixelmon;
        }

        public PixelmonBuffSettings getPixelmon() {
            return pixelmon;
        }
    }

    public enum ReloadOutcome { BUSY, SUCCESS, FAILURE, UNAVAILABLE }

    public interface ReloadListener {
        void onReloadResult(ReloadOutcome outcome, String detail);
    }

    /** Receives every applied snapshot on the primary thread; failures must not escape. */
    public interface SnapshotListener {
        void onBuffSnapshotApplied(Snapshot snapshot);

        /**
         * Operator-facing state of the optional integration this listener drives. The default
         * keeps every existing implementation source compatible and reports only that nothing is
         * known, so no status line ever claims an integration is active without a real report.
         */
        default String diagnostics() {
            return "state=unknown";
        }
    }

    public static Snapshot readSnapshot(Path file) throws IOException {
        YamlConfiguration yaml = StartupFiles.readYaml(file);
        return new Snapshot(GuildBuffConfiguration.fromYaml(yaml), PixelmonBuffSettings.parse(yaml));
    }

    public void setSnapshotListener(SnapshotListener snapshotListener) {
        requirePrimaryThread();
        this.snapshotListener = snapshotListener;
    }

    /** Starts event-driven granting and preloads the players who are already online. */
    public void start(Snapshot initial) {
        requirePrimaryThread();
        if (running) {
            return;
        }
        running = true;
        try {
            apply(initial == null ? new Snapshot(GuildBuffConfiguration.disabled(), PixelmonBuffSettings.disabled()) : initial);
        } catch (IllegalArgumentException invalid) {
            plugin.getLogger().warning("无法加载 buff.yml，等级 BUFF 已停用。" + invalid.getMessage());
            apply(new Snapshot(GuildBuffConfiguration.disabled(), PixelmonBuffSettings.disabled()));
        }
        notifySnapshotListener();
        regrantOnlinePlayers();
    }

    public void stop() {
        requirePrimaryThread();
        running = false;
        cancelTask();
        pendingReload = null;
        deadlines.clearAll();
        commands.clear();
        levels.clear();
        memberGuildIds.clear();
        observedMembers.clear();
        observedLevels.clear();
        potionTypes = Collections.emptyMap();
        currentSnapshot = null;
    }

    /**
     * Guild level for optional integrations. It reads a concurrent, incrementally maintained map
     * and is therefore safe from any thread; 0 means "no committed guild level" and is never a
     * real guild level.
     */
    public int levelOf(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        Integer level = levels.get(playerId);
        return level == null ? 0 : level.intValue();
    }

    /**
     * Operator-facing status of the buff service: the ordinary buff.yml switch, whether the
     * service is running and the optional integration's own report (a missing bridge or a failed
     * bridge start shows up there, and an integration that was never wired is reported as
     * disabled). Never throws, so command output and the admin GUI can print it verbatim.
     */
    public String diagnostics() {
        return describeState(running, configuration.isEnabled(), pixelmonDiagnostics(snapshotListener),
                snapshotListenerFailing);
    }

    /** Composes the status line from plain values so it can be unit tested without a server. */
    static String describeState(boolean running, boolean ordinaryEnabled, String pixelmon, boolean integrationFailing) {
        StringBuilder text = new StringBuilder("普通BUFF=").append(ordinaryEnabled ? "启用" : "停用");
        text.append("; 服务=").append(running ? "运行中" : "已停用");
        if (integrationFailing) {
            // A listener that already threw is never reported as active, whatever it claims: its
            // own report is dropped instead of being printed next to the failure.
            text.append("; Pixelmon=state=failed（集成回调失败，已停用）");
        } else if (pixelmon == null) {
            text.append("; Pixelmon=禁用（集成未接入）");
        } else {
            text.append("; Pixelmon=").append(pixelmon);
        }
        return text.toString();
    }

    /** A broken optional integration must never break the status output of the ordinary buffs. */
    private static String pixelmonDiagnostics(SnapshotListener listener) {
        if (listener == null) {
            return null;
        }
        try {
            String report = listener.diagnostics();
            return report == null ? "state=unknown" : report;
        } catch (RuntimeException | LinkageError failure) {
            // Only the exception type is printed: a raw message may carry paths or credentials.
            return "state=unavailable; reason=" + failure.getClass().getSimpleName();
        }
    }

    /** Immediate grant on join; console commands still honour the interval across relogs. */
    public void onJoin(Player player) {
        requirePrimaryThread();
        if (!running || player == null) {
            return;
        }
        grant(player, System.currentTimeMillis());
        reschedule();
    }

    /** Drops only volatile deadlines; the command claim survives so a quick relog stays deduped. */
    public void onQuit(UUID playerId) {
        requirePrimaryThread();
        if (playerId == null) {
            return;
        }
        deadlines.clear(playerId);
        // The cleared deadline may have been the armed one, so the pending task is re-armed.
        reschedule();
    }

    /** Death removes effects and deadlines; nothing is refreshed until the player respawns. */
    public void onDeath(Player player) {
        requirePrimaryThread();
        if (player == null) {
            return;
        }
        deadlines.clear(player.getUniqueId());
        reschedule();
    }

    public void onRespawn(Player player) {
        requirePrimaryThread();
        if (!running || player == null) {
            return;
        }
        grant(player, System.currentTimeMillis());
        reschedule();
    }

    /**
     * Explicit administrator reload. The document is read and fully validated on the file thread
     * before anything is published, so an invalid buff.yml keeps the previous configuration.
     */
    public void reloadAsync(ReloadListener listener) {
        requirePrimaryThread();
        if (!running) {
            if (listener != null) {
                listener.onReloadResult(ReloadOutcome.UNAVAILABLE, "BUFF 服务尚未就绪或已停用");
            }
            return;
        }
        if (pendingReload != null) {
            if (listener != null) {
                listener.onReloadResult(ReloadOutcome.BUSY, null);
            }
            return;
        }
        final CompletableFuture<Snapshot> pending = CompletableFuture.supplyAsync(() -> {
            try {
                return readSnapshot(file);
            } catch (IOException | RuntimeException failure) {
                throw new CompletionException(failure);
            }
        }, fileWorker);
        pendingReload = pending;
        pending.whenComplete((snapshot, failure) -> deliverReload(pending, snapshot, failure, listener));
    }

    private void deliverReload(final CompletableFuture<Snapshot> pending, final Snapshot snapshot,
                               final Throwable failure, final ReloadListener listener) {
        Runnable publish = () -> {
            if (pendingReload == pending) {
                pendingReload = null;
            }
            if (!running) {
                return;
            }
            try {
                if (failure != null) {
                    throw new CompletionException(failure);
                }
                apply(snapshot);
            } catch (RuntimeException invalid) {
                String detail = describe(invalid);
                plugin.getLogger().warning("无法重载 buff.yml，保留上一份有效配置。" + detail);
                if (listener != null) {
                    listener.onReloadResult(ReloadOutcome.FAILURE, detail);
                }
                return;
            }
            notifySnapshotListener();
            regrantOnlinePlayers();
            if (listener != null) {
                listener.onReloadResult(ReloadOutcome.SUCCESS, null);
            }
        };
        try {
            plugin.getServer().getScheduler().runTask(plugin, publish);
        } catch (RuntimeException disabled) {
            // The plugin was disabled while the file thread was reading; nothing may be published.
            if (pendingReload == pending) {
                pendingReload = null;
            }
            plugin.getLogger().warning("插件正在停用，已忽略 buff.yml 的重载结果。");
        }
    }

    @Override
    public void onGuildCommitted(Guild guild) {
        if (guild == null || !Bukkit.isPrimaryThread()) {
            return;
        }
        long guildId = guild.getId().value();
        Long key = Long.valueOf(guildId);
        Set<UUID> members = memberIds(guild);
        int level = guild.getLevel();
        Set<UUID> previousMembers = observedMembers.put(key, members);
        Integer previousLevel = observedLevels.put(key, Integer.valueOf(level));
        boolean levelChanged = previousLevel == null || previousLevel.intValue() != level;
        for (UUID memberId : members) {
            levels.put(memberId, Integer.valueOf(level));
            memberGuildIds.put(memberId, key);
        }
        Set<UUID> joined = new LinkedHashSet<UUID>();
        if (previousMembers == null) {
            joined.addAll(members);
        } else {
            for (UUID memberId : members) {
                if (!previousMembers.contains(memberId)) {
                    joined.add(memberId);
                }
            }
            for (UUID removed : previousMembers) {
                if (members.contains(removed)) {
                    continue;
                }
                deadlines.clear(removed);
                if (key.equals(memberGuildIds.remove(removed))) {
                    levels.remove(removed);
                }
            }
        }
        // Unrelated committed changes (bank, motd, tag, roles) must not re-grant anything.
        if (!running) {
            return;
        }
        if (!levelChanged && joined.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        // A level change affects every member; a membership change only the new arrivals.
        for (UUID memberId : levelChanged ? members : joined) {
            refresh(memberId, now);
        }
        reschedule();
    }

    @Override
    public void onGuildDeleted(long guildId) {
        if (!Bukkit.isPrimaryThread()) {
            return;
        }
        Long key = Long.valueOf(guildId);
        Set<UUID> previousMembers = observedMembers.remove(key);
        observedLevels.remove(key);
        if (previousMembers == null) {
            return;
        }
        for (UUID memberId : previousMembers) {
            deadlines.clear(memberId);
            if (key.equals(memberGuildIds.remove(memberId))) {
                levels.remove(memberId);
            }
        }
        if (running) {
            reschedule();
        }
    }

    private void refresh(UUID playerId, long nowMillis) {
        Player player = plugin.getServer().getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            deadlines.clear(playerId);
            return;
        }
        grant(player, nowMillis);
    }

    private void grant(Player player, long nowMillis) {
        UUID playerId = player.getUniqueId();
        GuildView guild = guilds.findByMember(playerId).orElse(null);
        GuildBuffConfiguration.Definition definition = guild == null || !configuration.isEnabled()
                ? null : configuration.forLevel(guild.getLevel());
        if (definition == null) {
            // An explicit level entry is required: no level inherits another level's effects.
            deadlines.clear(playerId);
            return;
        }
        applyPotion(player, definition);
        if (commands.claim(playerId, nowMillis, definition.getGrantIntervalMillis())) {
            applyCommands(player, guild, definition);
        }
        deadlines.schedule(playerId, safeDeadline(nowMillis, definition.getGrantIntervalMillis()));
    }

    private void applyPotion(Player player, GuildBuffConfiguration.Definition definition) {
        GuildBuffConfiguration.Mode mode = definition.getMode();
        if (mode != GuildBuffConfiguration.Mode.POTION && mode != GuildBuffConfiguration.Mode.BOTH) {
            return;
        }
        for (Map.Entry<String, Integer> effect : definition.getEffects().entrySet()) {
            PotionEffectType type = potionTypes.get(effect.getKey());
            int amplifier = effect.getValue().intValue();
            PotionEffect existing = player.getPotionEffect(type);
            if (existing != null && !BuffPotionPolicy.shouldApply(amplifier, definition.getDurationTicks(),
                    existing.getAmplifier(), existing.getDuration())) {
                // A stronger or longer effect of unknown origin is never weakened or shortened.
                continue;
            }
            player.addPotionEffect(new PotionEffect(type, definition.getDurationTicks(), amplifier,
                    definition.isAmbient(), definition.hasParticles()), true);
        }
    }

    private void applyCommands(Player player, GuildView guild, GuildBuffConfiguration.Definition definition) {
        GuildBuffConfiguration.Mode mode = definition.getMode();
        if (mode != GuildBuffConfiguration.Mode.COMMAND && mode != GuildBuffConfiguration.Mode.BOTH) {
            return;
        }
        for (String template : definition.getCommands()) {
            String command = BuffCommandTemplate.render(template, player.getName(), guild.getNamePlain(), guild.getLevel());
            if (command.length() == 0) {
                continue;
            }
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
            } catch (RuntimeException failure) {
                plugin.getLogger().warning("执行 buff.yml 命令失败：" + command + "（" + failure.getMessage() + "）");
            }
        }
    }

    private void apply(Snapshot snapshot) {
        Map<String, PotionEffectType> resolved = new HashMap<String, PotionEffectType>();
        for (String name : snapshot.configuration.potionNames()) {
            PotionEffectType type = PotionEffectType.getByName(name);
            if (type == null) {
                throw new IllegalArgumentException("未知药水效果 " + name);
            }
            resolved.put(name, type);
        }
        configuration = snapshot.configuration;
        potionTypes = resolved;
        currentSnapshot = snapshot;
        plugin.getLogger().info("已加载 SodaGuild buff.yml，enabled=" + configuration.isEnabled());
    }

    private void notifySnapshotListener() {
        SnapshotListener current = snapshotListener;
        if (current == null) {
            return;
        }
        try {
            current.onBuffSnapshotApplied(currentSnapshot);
            snapshotListenerFailing = false;
        } catch (RuntimeException | LinkageError failure) {
            // Optional integrations fail on their own; ordinary buffs keep working.
            if (!snapshotListenerFailing) {
                snapshotListenerFailing = true;
                plugin.getLogger().warning("buff.yml 可选集成已停用：" + describe(failure));
            }
        }
    }

    private void regrantOnlinePlayers() {
        deadlines.clearAll();
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            grant(player, now);
        }
        reschedule();
    }

    private void tick() {
        requirePrimaryThread();
        task = null;
        scheduledFor = Long.MAX_VALUE;
        if (!running) {
            return;
        }
        long now = System.currentTimeMillis();
        commands.prune(now, commandRetentionMillis());
        for (UUID playerId : deadlines.takeDue(now, MAX_GRANTS_PER_TICK)) {
            Player player = plugin.getServer().getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                continue;
            }
            grant(player, now);
        }
        reschedule();
    }

    /** Keeps exactly one task armed for the nearest deadline; no task when nothing is pending. */
    private void reschedule() {
        if (!running) {
            cancelTask();
            return;
        }
        long nearest = deadlines.nearestDeadline();
        if (nearest == Long.MAX_VALUE) {
            cancelTask();
            return;
        }
        if (task != null && scheduledFor == nearest) {
            return;
        }
        cancelTask();
        long delayMillis = nearest - System.currentTimeMillis();
        long ticks = delayMillis <= 0L ? 1L : (delayMillis + 49L) / 50L;
        try {
            task = plugin.getServer().getScheduler().runTaskLater(plugin, this::tick, ticks);
            scheduledFor = nearest;
        } catch (RuntimeException disabled) {
            task = null;
            scheduledFor = Long.MAX_VALUE;
            plugin.getLogger().warning("无法调度 BUFF 刷新任务，将在下一次事件时重试。");
        }
    }

    private void cancelTask() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        scheduledFor = Long.MAX_VALUE;
    }

    private long commandRetentionMillis() {
        long interval = configuration.maxGrantIntervalMillis();
        return interval > MIN_COMMAND_RETENTION_MILLIS ? interval : MIN_COMMAND_RETENTION_MILLIS;
    }

    private static Set<UUID> memberIds(Guild guild) {
        Set<UUID> members = new LinkedHashSet<UUID>();
        for (GuildMember member : guild.getMemberList()) {
            members.add(member.getPlayerId());
        }
        return Collections.unmodifiableSet(members);
    }

    private static String describe(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null ? cause.getClass().getSimpleName() : message;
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

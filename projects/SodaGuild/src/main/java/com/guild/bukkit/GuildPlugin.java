package com.guild.bukkit;

import com.guild.api.GuildAPIProvider;
import com.guild.bukkit.command.GuildChatCommand;
import com.guild.bukkit.command.GuildCommand;
import com.guild.bukkit.command.GuildGuiCommand;
import com.guild.bukkit.gui.GuildGuiController;
import com.guild.bukkit.listener.GuildChatListener;
import com.guild.bukkit.listener.GuildPlayerListener;
import com.guild.bukkit.placeholder.GuildPlaceholderExpansion;
import com.guild.bukkit.service.AsyncGuildOperations;
import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.EconomyGateway;
import com.guild.bukkit.service.GuildBuffService;
import com.guild.bukkit.service.GuildCapacity;
import com.guild.bukkit.service.GuildServiceException;
import com.guild.bukkit.service.GuildUpgradeRules;
import com.guild.bukkit.service.GuildValidationPolicy;
import com.guild.bukkit.service.JdbcGuildRepositoryAdapter;
import com.guild.bukkit.service.ReflectiveVaultEconomyGateway;
import com.guild.bukkit.startup.PreparedStartup;
import com.guild.bukkit.startup.StartupFiles;
import com.guild.core.Guild;
import com.guild.persistence.MigrationReport;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

/** Bukkit/Spigot 1.12.2 entry point. The primary thread owns runtime registration and cache publication. */
public final class GuildPlugin extends JavaPlugin {
    private ExecutorService fileWorker;
    private CompletableFuture<PreparedStartup> preparation;
    private CompletableFuture<List<Guild>> loading;
    private CompletableFuture<Void> shutdownComplete = CompletableFuture.completedFuture(null);
    private BukkitTask startupPoll;
    private volatile FileConfiguration loadedConfig = new YamlConfiguration();
    private JdbcGuildRepositoryAdapter repository;
    private BukkitGuildService service;
    private AsyncGuildOperations operations;
    private EconomyGateway economy;
    private GuildUpgradeRules upgradeRules;
    private GuildBuffService buffs;
    private LegacyGuildApiAdapter legacyApi;
    private BukkitTask pendingRequestCleanup;
    private Runnable unregisterPlaceholder;

    @Override
    public void onEnable() {
        try {
            requireLegacyUnloaded();
            registerWaitingCommands();
            Path directory = getDataFolder().toPath();
            Logger logger = getLogger();
            fileWorker = Executors.newSingleThreadExecutor(task -> {
                Thread worker = new Thread(task, "SodaGuild-files");
                worker.setDaemon(true);
                return worker;
            });
            preparation = shutdownComplete.handleAsync((unused, previousFailure) -> {
                try {
                    return StartupFiles.prepare(directory, this::getResource, logger::warning);
                } catch (IOException failure) {
                    throw new CompletionException(failure);
                }
            }, fileWorker);
            startupPoll = getServer().getScheduler().runTaskTimer(this, this::advanceStartup, 1L, 1L);
            logger.info("正在后台准备配置和 SQLite 数据，并等待公会存储就绪。");
        } catch (RuntimeException | LinkageError failure) {
            failStartup(failure);
        }
    }

    @Override
    public FileConfiguration getConfig() {
        return loadedConfig;
    }

    @Override
    public void reloadConfig() {
        ExecutorService worker = fileWorker;
        if (worker == null || loading == null) return;
        Path directory = getDataFolder().toPath();
        Logger logger = getLogger();
        try {
            // Keep Bukkit's synchronous method contract for callers outside this plugin.
            loadedConfig = CompletableFuture.supplyAsync(() -> {
                try {
                    return StartupFiles.reloadConfig(directory, this::getResource, logger::warning);
                } catch (IOException failure) {
                    throw new CompletionException(failure);
                }
            }, worker).join();
        } catch (RuntimeException failure) {
            Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
            logger.warning("无法重载 SodaGuild 配置，保留当前配置。" + cause.getMessage());
        }
    }

    private void advanceStartup() {
        if (!isEnabled() || !preparation.isDone()) return;
        try {
            PreparedStartup prepared = preparation.join();
            if (loading == null) {
                requireLegacyUnloaded();
                startStorage(prepared);
            }
            if (!loading.isDone()) return;
            requireLegacyUnloaded();
            service.startWithLoaded(loading.join());
            logMigrationResult();
            registerRuntime(prepared);
            cancelStartupPoll();
            getLogger().info("SodaGuild 已就绪，公会数 " + service.listGuilds().size() + "。");
        } catch (RuntimeException | LinkageError failure) {
            failStartup(failure);
        }
    }

    private void startStorage(PreparedStartup prepared) {
        loadedConfig = prepared.getConfig();
        repository = new JdbcGuildRepositoryAdapter(prepared.getStorage(), prepared.isAutoMigrate(),
                prepared.getBackupDirectory());
        GuildValidationPolicy validationPolicy = new GuildValidationPolicy(
                getConfig().getInt("guild.min-name-length", 3),
                getConfig().getInt("guild.max-name-length", 16),
                getConfig().getInt("guild.max-title-length", 16),
                getConfig().getInt("guild.max-tag-length", 4));
        service = new BukkitGuildService(repository, Bukkit::isPrimaryThread, new GuildCapacity(
                Math.max(1, getConfig().getInt("guild.base-members", 30)),
                Math.max(0, getConfig().getInt("guild.members-per-level", 5))), validationPolicy);
        operations = new AsyncGuildOperations(this, service, repository, validationPolicy);
        loading = operations.openAndLoad();
    }

    private void registerRuntime(PreparedStartup prepared) {
        MessageService messages = new MessageService(prepared.getMessages());
        GuildAuthorizer authorizer = new GuildAuthorizer(service);
        GuildFeatures features = new GuildFeatures(this);
        GuildChatState chatState = new GuildChatState();
        GuildChatRouter chatRouter = new GuildChatRouter(service, messages, features);
        GuildGuiController gui = new GuildGuiController(service, operations, authorizer, messages, features);
        economy = ReflectiveVaultEconomyGateway.discover(this);
        upgradeRules = new GuildUpgradeRules(Math.max(1, getConfig().getInt("guild.max-level", 100)),
                Math.max(1L, getConfig().getLong("guild.upgrade-experience-base", 500L)),
                Math.max(0L, getConfig().getLong("guild.level-up-cost", 100000L)));
        buffs = new GuildBuffService(this, service, prepared.getBuffFile(), fileWorker);
        buffs.start(prepared.getBuffs());
        pendingRequestCleanup = getServer().getScheduler().runTaskTimer(this, service::expirePendingRequests,
                20L * 60L, 20L * 60L);
        registerCommands(messages, authorizer, chatState, chatRouter, gui, features);
        getServer().getPluginManager().registerEvents(new GuildChatListener(this, chatState, chatRouter), this);
        getServer().getPluginManager().registerEvents(new GuildPlayerListener(this, chatState, operations, buffs, service, messages, features), this);
        getServer().getPluginManager().registerEvents(gui, this);
        legacyApi = new LegacyGuildApiAdapter(service, operations, economy, upgradeRules);
        GuildAPIProvider.register(legacyApi);
        registerPlaceholderExpansion();
    }

    private void requireLegacyUnloaded() {
        for (Plugin plugin : getServer().getPluginManager().getPlugins()) {
            if (plugin != this && "Guild".equalsIgnoreCase(plugin.getName())) {
                throw new IllegalStateException("检测到已加载的旧 Guild。请停服，移出旧 Guild JAR 后重新启动。");
            }
        }
    }

    private void failStartup(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException || cause instanceof GuildServiceException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        getLogger().severe("无法启动 SodaGuild。" + cause.getMessage());
        getServer().getPluginManager().disablePlugin(this);
    }

    private void cancelStartupPoll() {
        if (startupPoll == null) return;
        startupPoll.cancel();
        startupPoll = null;
    }

    @Override
    public void onDisable() {
        cancelStartupPoll();
        if (pendingRequestCleanup != null) {
            pendingRequestCleanup.cancel();
            pendingRequestCleanup = null;
        }
        if (unregisterPlaceholder != null) {
            try {
                unregisterPlaceholder.run();
            } catch (RuntimeException | LinkageError failure) {
                getLogger().warning("注销 PlaceholderAPI guild expansion 失败。" + failure.getMessage());
            }
            unregisterPlaceholder = null;
        }
        if (legacyApi != null) GuildAPIProvider.unregister(legacyApi);
        if (buffs != null) buffs.stop();
        closeStorageAndFiles();
        if (service != null) service.stop();
        service = null;
        operations = null;
        repository = null;
        economy = null;
        upgradeRules = null;
        buffs = null;
        legacyApi = null;
        loading = null;
        preparation = null;
        fileWorker = null;
    }

    private void closeStorageAndFiles() {
        ExecutorService worker = fileWorker;
        if (worker == null) return;
        CompletableFuture<Void> repositoryClosed;
        if (operations != null) {
            repositoryClosed = operations.shutdown();
        } else if (repository != null) {
            repositoryClosed = CompletableFuture.runAsync(repository::close, worker);
        } else {
            repositoryClosed = CompletableFuture.completedFuture(null);
        }
        CompletableFuture<PreparedStartup> files = preparation == null ? CompletableFuture.completedFuture(null)
                : preparation.handle((prepared, failure) -> prepared);
        Logger logger = getLogger();
        shutdownComplete = repositoryClosed.handle((unused, failure) -> {
            if (failure != null) logger.warning("关闭 SodaGuild 存储时出现错误。" + failure.getClass().getSimpleName());
            return null;
        }).thenCombine(files, (unused, prepared) -> prepared).thenAcceptAsync(prepared -> {
            if (prepared != null) {
                try {
                    prepared.close();
                } catch (IOException failure) {
                    logger.warning("释放 SodaGuild 数据目录锁失败。" + failure.getMessage());
                }
            }
        }, worker).whenComplete((unused, failure) -> worker.shutdown());
    }

    private void logMigrationResult() {
        MigrationReport report = repository.getMigrationReport();
        if (report == null) {
            getLogger().info("已验证现有 v4 数据库架构（自动迁移已关闭）。");
            return;
        }
        getLogger().info("数据库迁移结果 applied=" + report.isApplied() + ", current=" + report.isAlreadyCurrent()
                + ", guilds=" + report.getGuildCount() + ", members=" + report.getMemberCount());
        if (report.getBackupPath() != null) {
            getLogger().info("v3 SQLite 备份 " + report.getBackupPath() + " SHA-256=" + report.getBackupSha256());
        }
        if (report.getLegacyOnlyPermissionCount() > 0) {
            getLogger().warning(report.getLegacyOnlyPermissionCount() + " 条旧权限仅保留在 guild_permissions_v3_legacy 表中。");
        }
    }

    private PluginCommand requireCommand(String name) {
        PluginCommand command = getCommand(name);
        if (command == null) throw new IllegalStateException("plugin.yml 未声明命令 " + name);
        return command;
    }

    private void registerWaitingCommands() {
        for (String name : new String[] {"sodaguild", "guildchat", "guildgui"}) {
            PluginCommand command = requireCommand(name);
            command.setExecutor((sender, ignored, label, args) -> {
                sender.sendMessage("SodaGuild 正在启动，请稍候。");
                return true;
            });
            command.setTabCompleter((sender, ignored, alias, args) -> Collections.emptyList());
        }
    }

    private void registerCommands(MessageService messages, GuildAuthorizer authorizer, GuildChatState state,
                                  GuildChatRouter router, GuildGuiController gui, GuildFeatures features) {
        GuildCommand guild = new GuildCommand(service, operations, authorizer, messages, economy, upgradeRules, state, router, gui, features);
        PluginCommand root = requireCommand("sodaguild");
        root.setExecutor(guild);
        root.setTabCompleter(guild);
        PluginCommand chat = requireCommand("guildchat");
        chat.setExecutor(new GuildChatCommand(state, router, messages));
        chat.setTabCompleter(null);
        PluginCommand guiCommand = requireCommand("guildgui");
        guiCommand.setExecutor(new GuildGuiCommand(gui, messages));
        guiCommand.setTabCompleter(null);
    }

    private void registerPlaceholderExpansion() {
        if (!getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) return;
        GuildPlaceholderExpansion expansion = new GuildPlaceholderExpansion(service, economy, upgradeRules,
                getConfig().getString("placeholder.guild-name-prefix", ""),
                getConfig().getString("placeholder.guild-name-suffix", ""), getDescription().getVersion());
        if (expansion.register()) {
            unregisterPlaceholder = () -> {
                if (expansion.getPlaceholderAPI() != null && expansion.getPlaceholderAPI().getLocalExpansionManager()
                        .findExpansionByIdentifier(expansion.getIdentifier()).orElse(null) == expansion) {
                    expansion.unregister();
                }
            };
            getLogger().info("已注册 PlaceholderAPI guild expansion。");
        } else {
            getLogger().warning("PlaceholderAPI guild expansion 注册失败，请检查重复标识符。");
        }
    }
}

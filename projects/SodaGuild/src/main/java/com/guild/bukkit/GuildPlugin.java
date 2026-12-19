package com.guild.bukkit;

import com.guild.api.GuildAPIProvider;
import com.guild.bukkit.activity.ActivityRuntime;
import com.guild.bukkit.activity.ActivitySettings;
import com.guild.bukkit.activity.BukkitActivityGlue;
import com.guild.bukkit.activity.JdbcActivityLedgerPort;
import com.guild.bukkit.command.GuildChatCommand;
import com.guild.bukkit.command.GuildCommand;
import com.guild.bukkit.command.GuildGuiCommand;
import com.guild.bukkit.gui.GuildActivityPanel;
import com.guild.bukkit.gui.GuildGuiController;
import com.guild.bukkit.gui.GuildGuiInput;
import com.guild.bukkit.listener.GuildChatListener;
import com.guild.bukkit.listener.GuildPlayerListener;
import com.guild.bukkit.placeholder.GuildDisplaySnapshots;
import com.guild.bukkit.placeholder.GuildPlaceholderExpansion;
import com.guild.bukkit.pixelmon.PixelmonBuffs;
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
    private volatile ActivityRuntime activity;
    private com.guild.bukkit.gui.admin.GuildAdminGui adminGui;
    private com.guild.bukkit.service.GuildAdminOperations adminOperations;
    private com.guild.bukkit.service.StorageManagementService storageManagement;
    private com.guild.persistence.StorageConfig restoreTarget;
    private GuildValidationPolicy validationPolicy;
    private final java.util.Map<Long, java.util.Set<java.util.UUID>> activityMembers = new java.util.HashMap<>();
    private PixelmonBuffs pixelmonBuffs;
    private GuildDisplaySnapshots displaySnapshots;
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
            FileConfiguration updated = CompletableFuture.supplyAsync(() -> {
                try {
                    return StartupFiles.reloadConfig(directory, this::getResource, logger::warning);
                } catch (IOException failure) {
                    throw new CompletionException(failure);
                }
            }, worker).join();
            ActivityRuntime currentActivity = activity;
            ActivitySettings activitySettings = BukkitActivityGlue.readSettings(updated);
            if (currentActivity != null && !Bukkit.isPrimaryThread()) {
                getServer().getScheduler().runTask(this, () -> applyReload(updated, currentActivity, activitySettings));
            } else {
                applyReload(updated, currentActivity, activitySettings);
            }
        } catch (RuntimeException failure) {
            Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
            logger.warning("无法重载 SodaGuild 配置，保留当前配置。" + cause.getMessage());
        }
    }

    private void applyReload(FileConfiguration updated, ActivityRuntime previous, ActivitySettings settings) {
        if (!isEnabled() || activity != previous) return;
        if (previous != null) previous.reload(settings);
        loadedConfig = updated;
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

    private java.util.List<com.guild.persistence.SchemaExtension> schemaExtensions() {
        return java.util.Arrays.asList(com.guild.persistence.AdminSchema.extension(), new com.guild.persistence.SchemaExtension() {
            @Override public String name() { return com.guild.persistence.ActivitySchema.NAME; }

            @Override public List<String> tables() {
                return java.util.Arrays.asList(com.guild.persistence.ActivitySchema.TABLES);
            }

            @Override public void create(java.sql.Connection connection, com.guild.persistence.DatabaseDialect dialect)
                    throws java.sql.SQLException {
                com.guild.persistence.ActivitySchema.create(connection, dialect);
            }
        });
    }
    private void startStorage(PreparedStartup prepared) {
        loadedConfig = prepared.getConfig();
        restoreTarget = prepared.getRestoreTarget();
        repository = new JdbcGuildRepositoryAdapter(prepared.getStorage(), prepared.isAutoMigrate(),
                prepared.getBackupDirectory(), schemaExtensions());
        validationPolicy = new GuildValidationPolicy(
                getConfig().getInt("guild.min-name-length", 3),
                getConfig().getInt("guild.max-name-length", 16),
                getConfig().getInt("guild.max-title-length", 16),
                getConfig().getInt("guild.max-tag-length", 4));
        service = new BukkitGuildService(repository, Bukkit::isPrimaryThread, new GuildCapacity(
                Math.max(1, getConfig().getInt("guild.base-members", 30)),
                Math.max(0, getConfig().getInt("guild.members-per-level", 5))), validationPolicy, createDisplaySnapshots());
        // The buff service observes the committed cache, so it must exist before the preload.
        buffs = new GuildBuffService(this, service, prepared.getBuffFile(), fileWorker);
        service.setObserver(buffs);
        operations = new AsyncGuildOperations(this, service, repository, validationPolicy);
        loading = operations.openAndLoad();
    }

    /** Built before the storage preload so the first committed guilds are published into it. */
    private GuildDisplaySnapshots createDisplaySnapshots() {
        displaySnapshots = new GuildDisplaySnapshots(
                getConfig().getString("placeholder.guild-name-prefix", ""),
                getConfig().getString("placeholder.guild-name-suffix", ""),
                getConfig().getString("placeholder.chat-prefix-name-format", GuildDisplaySnapshots.DEFAULT_NAME_FORMAT),
                getConfig().getString("placeholder.chat-prefix-tag-format", GuildDisplaySnapshots.DEFAULT_TAG_FORMAT),
                getConfig().getBoolean("features.tag-enabled", true));
        return displaySnapshots;
    }

    /**
     * Builds the optional Pixelmon integration and its buff.yml bridge. A runtime whose Pixelmon
     * layout does not match fails here once and leaves the rest of the plugin untouched; the
     * failure is still reported through the listener's diagnostics, so admin status output shows
     * why Pixelmon features stay off instead of a silent "no listener".
     */
    private GuildBuffService.SnapshotListener createPixelmonBuffs() {
        final GuildBuffService buffService = buffs;
        final PixelmonBuffs pixelmon;
        try {
            pixelmon = new PixelmonBuffs(this, buffService::levelOf, Bukkit::isPrimaryThread);
        } catch (RuntimeException | LinkageError failure) {
            getLogger().warning("Pixelmon 加成已停用：" + failure.getClass().getSimpleName()
                    + (failure.getMessage() == null ? "" : "：" + failure.getMessage()));
            // Only the exception type reaches the status output; the full message stays in the log.
            final String reason = failure.getClass().getSimpleName();
            return new GuildBuffService.SnapshotListener() {
                @Override public void onBuffSnapshotApplied(GuildBuffService.Snapshot snapshot) {
                    // No bridge was built, so there is nothing to reload.
                }
                @Override public String diagnostics() {
                    return "state=unavailable; reason=" + reason;
                }
            };
        }
        pixelmonBuffs = pixelmon;
        return new GuildBuffService.SnapshotListener() {
            @Override public void onBuffSnapshotApplied(GuildBuffService.Snapshot snapshot) {
                pixelmon.reload(snapshot.getPixelmon());
            }
            @Override public String diagnostics() {
                return pixelmon.diagnostics();
            }
        };
    }

    private void registerRuntime(PreparedStartup prepared) {
        MessageService messages = new MessageService(prepared.getMessages());
        GuildAuthorizer authorizer = new GuildAuthorizer(service);
        GuildFeatures features = new GuildFeatures(this);
        GuildChatState chatState = new GuildChatState();
        GuildChatRouter chatRouter = new GuildChatRouter(service, messages, features);
        economy = ReflectiveVaultEconomyGateway.discover(this);
        upgradeRules = new GuildUpgradeRules(Math.max(1, getConfig().getInt("guild.max-level", 100)),
                Math.max(1L, getConfig().getLong("guild.upgrade-experience-base", 500L)),
                Math.max(0L, getConfig().getLong("guild.level-up-cost", 100000L)));
        startActivity();
        GuildGuiInput input = new GuildGuiInput(this, messages);
        GuildGuiController gui = new GuildGuiController(service, operations, authorizer, messages, features,
                economy, upgradeRules, chatState, chatRouter, input, activityPanel());
        storageManagement = new com.guild.bukkit.service.StorageManagementService(getDataFolder().toPath(), getDescription().getVersion())
                .withSchemaExtensions(schemaExtensions());
        adminOperations = new com.guild.bukkit.service.GuildAdminOperations(service, operations,
                new com.guild.persistence.JdbcAdminStore(repository::getDataSource, false), validationPolicy,
                upgradeRules.getMaxLevel(), com.guild.persistence.ActivityAdminDeleteContributor.create(), getLogger())
                .withStorage(repository.getStorageConfig(), storageManagement)
                .withActivityLedger(new com.guild.persistence.GuildActivityRepository(repository.getDataSource()));
        adminGui = new com.guild.bukkit.gui.admin.GuildAdminGui(this, service, operations, messages, features,
                input, upgradeRules, buffs, adminOperations);
        adminGui.setStorageActions(storageActions());
        getServer().getPluginManager().registerEvents(adminGui, this);
        buffs.setSnapshotListener(createPixelmonBuffs());
        buffs.start(prepared.getBuffs());
        pendingRequestCleanup = getServer().getScheduler().runTaskTimer(this, service::expirePendingRequests,
                20L * 60L, 20L * 60L);
        registerCommands(messages, authorizer, chatState, chatRouter, gui, features);
        getServer().getPluginManager().registerEvents(new GuildChatListener(this, chatState, chatRouter), this);
        getServer().getPluginManager().registerEvents(new GuildPlayerListener(this, chatState, operations, buffs, service, messages, features, activity), this);
        getServer().getPluginManager().registerEvents(gui, this);
        legacyApi = new LegacyGuildApiAdapter(service, operations, economy, upgradeRules);
        GuildAPIProvider.register(legacyApi);
        registerPlaceholderExpansion();
    }

    private void startActivity() {
        ActivitySettings settings;
        try {
            settings = BukkitActivityGlue.readSettings(getConfig());
        } catch (IllegalArgumentException invalid) {
            getLogger().warning("公会在线奖励配置无效，模块保持停用。" + invalid.getMessage());
            settings = ActivitySettings.disabled();
        }
        final JdbcActivityLedgerPort port = new JdbcActivityLedgerPort(repository.getDataSource(), operations, () -> {
            ActivityRuntime current = activity;
            return current == null ? ActivitySettings.disabled() : current.getSettings();
        });
        final ActivityRuntime runtime = BukkitActivityGlue.create(this, service, economy, settings, port);
        activity = runtime;
        BukkitGuildService.Observer observer = activityObserver(runtime);
        service.setActivityObserver(observer);
        for (com.guild.bukkit.service.GuildView guild : service.listGuilds()) {
            java.util.Set<java.util.UUID> members = new java.util.HashSet<>();
            for (com.guild.bukkit.service.GuildView.MemberView member : guild.getMembers()) members.add(member.getPlayerId());
            activityMembers.put(guild.getId(), members);
        }
        port.initialize().whenComplete((available, failure) -> {
            if (!isEnabled()) return;
            getServer().getScheduler().runTask(this, () -> {
                if (activity != runtime) return;
                if (failure == null && Boolean.TRUE.equals(available)) {
                    runtime.start();
                } else {
                    getLogger().warning("公会在线奖励账本不可用，已暂停发放。");
                }
            });
        });
    }
    private GuildActivityPanel activityPanel() {
        return new GuildActivityPanel() {
            @Override public Snapshot snapshot(long guildId, java.util.UUID playerId) {
                return activitySnapshot(guildId, playerId, null);
            }

            @Override public void load(long guildId, java.util.UUID playerId, java.util.function.Consumer<Snapshot> completed) {
                ActivityRuntime runtime = activity;
                if (runtime == null || !runtime.isRunning()) {
                    completed.accept(snapshot(guildId, playerId));
                    return;
                }
                runtime.report(playerId).whenComplete((report, failure) -> {
                    if (!isEnabled()) return;
                    getServer().getScheduler().runTask(GuildPlugin.this, () -> {
                        if (activity != runtime) return;
                        if (failure != null) {
                            completed.accept(Snapshot.unavailable("暂时无法读取奖励账本"));
                        } else {
                            completed.accept(activitySnapshot(guildId, playerId, report));
                        }
                    });
                });
            }
        };
    }

    private GuildActivityPanel.Snapshot activitySnapshot(long guildId, java.util.UUID playerId,
            com.guild.bukkit.activity.ActivityLedgerPort.DayReport report) {
        ActivityRuntime runtime = activity;
        if (runtime == null || !runtime.getSettings().isEnabled()) {
            return GuildActivityPanel.Snapshot.unavailable("公会在线奖励未启用");
        }
        if (!runtime.isRunning()) {
            return GuildActivityPanel.Snapshot.unavailable("公会在线奖励账本暂不可用");
        }
        com.guild.bukkit.activity.ActivityQuery.Status status = runtime.status(playerId);
        if (status.getGuildId() != 0L && status.getGuildId() != guildId) {
            return GuildActivityPanel.Snapshot.unavailable("公会归属已改变，请重新打开面板");
        }
        long nextMillis = status.getNextTierMillis();
        List<String> granted = new java.util.ArrayList<>();
        List<String> pending = new java.util.ArrayList<>();
        if (report != null) {
            for (com.guild.bukkit.activity.ActivityLedgerPort.RewardLine line : report.getLines()) {
                String label = "第 " + line.getTier() + " 档 · " + line.getType().name()
                        + (line.getAmount() > 0 ? " " + line.getAmount() : "");
                if (line.getStatus() == com.guild.bukkit.activity.ActivityLedgerPort.RewardStatus.SUCCEEDED) {
                    granted.add(label);
                } else {
                    pending.add(label + " · " + line.getStatus().name());
                }
            }
        }
        return new GuildActivityPanel.Snapshot(true, "", runtime.getSettings().getZone().getId(),
                status.getIntervalMinutes(), status.getTiersPerDay(), status.getSettledTiers(),
                status.getAccumulatedMillis() / 1000L, nextMillis < 0L ? -1L : (nextMillis + 999L) / 1000L,
                granted, pending);
    }

    private BukkitGuildService.Observer activityObserver(ActivityRuntime runtime) {
        return new BukkitGuildService.Observer() {
            @Override public void onGuildCommitted(Guild guild) {
                java.util.Set<java.util.UUID> members = new java.util.HashSet<>(guild.getMembers().keySet());
                java.util.Set<java.util.UUID> previous = activityMembers.put(guild.getId().value(), members);
                if (previous != null) {
                    for (java.util.UUID playerId : previous) {
                        if (!members.contains(playerId)) runtime.onGuildMembershipChanged(playerId);
                    }
                }
                for (java.util.UUID playerId : members) {
                    if (previous == null || !previous.contains(playerId)) runtime.onGuildMembershipChanged(playerId);
                }
            }

            @Override public void onGuildDeleted(long guildId) {
                java.util.Set<java.util.UUID> members = activityMembers.remove(guildId);
                if (members == null) return;
                for (java.util.UUID playerId : members) runtime.onGuildMembershipChanged(playerId);
            }
        };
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
        if (pixelmonBuffs != null) pixelmonBuffs.close();
        if (activity != null) activity.stop();
        activity = null;
        activityMembers.clear();
        closeStorageAndFiles();
        if (service != null) service.stop();
        service = null;
        operations = null;
        repository = null;
        economy = null;
        upgradeRules = null;
        buffs = null;
        pixelmonBuffs = null;
        if (displaySnapshots != null) displaySnapshots.clear();
        displaySnapshots = null;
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
        GuildCommand guild = new GuildCommand(service, operations, authorizer, messages, economy, upgradeRules, state, router, gui, features, buffs);
        PluginCommand root = requireCommand("sodaguild");
        guild.setAdminExtensions(this::handleAdminExtension);
        root.setExecutor(guild);
        root.setTabCompleter(guild);
        PluginCommand chat = requireCommand("guildchat");
        chat.setExecutor(new GuildChatCommand(state, router, messages));
        chat.setTabCompleter(null);
        PluginCommand guiCommand = requireCommand("guildgui");
        guiCommand.setExecutor(new GuildGuiCommand(gui, messages));
        guiCommand.setTabCompleter(null);
    }

    private boolean handleAdminExtension(org.bukkit.command.CommandSender sender, String[] args) {
        if (args.length < 2) return false;
        String action = args[1].toLowerCase(java.util.Locale.ROOT);
        if ("gui".equals(action)) {
            if (sender instanceof org.bukkit.entity.Player) adminGui.open((org.bukkit.entity.Player) sender);
            else sender.sendMessage("管理面板需要游戏内玩家。控制台可以使用 /sodaguild admin help 查看命令。");
            return true;
        }
        if ("storage".equals(action)) {
            if (allowedAdmin(sender, "storage")) handleStorageCommand(sender, args);
            return true;
        }
        if ("activity".equals(action)) {
            if (allowedAdmin(sender, "reconcile")) handleActivityReport(sender, args);
            return true;
        }
        if ("level".equals(action) || "experience".equals(action) || "delete".equals(action)) {
            if (allowedAdmin(sender, "delete".equals(action) ? "delete" : "edit")) handleAdminMutation(sender, action, args);
            return true;
        }
        return false;
    }

    private boolean allowedAdmin(org.bukkit.command.CommandSender sender, String node) {
        if (sender.hasPermission("guild.admin") || sender.hasPermission("guild.admin." + node)) return true;
        sender.sendMessage("你没有此 SodaGuild 管理权限。");
        return false;
    }

    private void handleAdminMutation(org.bukkit.command.CommandSender sender, String action, String[] args) {
        try {
            boolean experience = "experience".equals(action);
            int idIndex = experience ? 3 : 2;
            int revisionIndex = idIndex + 2;
            if (args.length <= revisionIndex + 1) {
                sender.sendMessage("用法: /sodaguild admin level <公会ID> <等级> <修订号> <原因>，experience <set|add|remove> <公会ID> <数量> <修订号> <原因>，delete <公会ID> <再次输入公会ID> <修订号> <原因>");
                return;
            }
            long guildId = Long.parseLong(args[idIndex]);
            long revision = Long.parseLong(args[revisionIndex]);
            String reason = String.join(" ", java.util.Arrays.copyOfRange(args, revisionIndex + 1, args.length)).trim();
            if (reason.isEmpty()) throw new IllegalArgumentException("需要填写操作原因");
            java.util.UUID actor = sender instanceof org.bukkit.entity.Player ? ((org.bukkit.entity.Player) sender).getUniqueId() : null;
            if ("delete".equals(action)) {
                adminResult(sender, "delete", adminOperations.deleteGuild(guildId, revision, actor, sender.getName(),
                        reason, args[idIndex + 1]), result -> "公会已删除，保留删除快照 " + result.getSnapshotKey());
                return;
            }
            if ("level".equals(action)) {
                int level = Integer.parseInt(args[idIndex + 1]);
                adminResult(sender, "edit", adminOperations.setLevel(guildId, level, revision, actor, sender.getName(), reason),
                        result -> "公会等级已设置为 " + result.getLevel());
                return;
            }
            long amount = Long.parseLong(args[idIndex + 1]);
            CompletableFuture<com.guild.bukkit.service.GuildView> operation;
            switch (args[2].toLowerCase(java.util.Locale.ROOT)) {
                case "set": operation = adminOperations.setExperience(guildId, amount, revision, actor, sender.getName(), reason); break;
                case "add": operation = adminOperations.addExperience(guildId, amount, revision, actor, sender.getName(), reason); break;
                case "remove": operation = adminOperations.removeExperience(guildId, amount, revision, actor, sender.getName(), reason); break;
                default: throw new IllegalArgumentException("经验操作应为 set、add 或 remove");
            }
            adminResult(sender, "edit", operation, result -> "公会经验已更新为 " + result.getExperience());
        } catch (IllegalArgumentException | GuildServiceException invalid) {
            sender.sendMessage("管理操作已拒绝：" + invalid.getMessage());
        }
    }

    private com.guild.bukkit.gui.admin.GuildStorageActions storageActions() {
        return new com.guild.bukkit.gui.admin.GuildStorageActions() {
            @Override public CompletableFuture<ExportResult> export(String name) {
                return operations.storageTask(() -> {
                    com.guild.persistence.snapshot.SnapshotExportResult result = storageManagement.export(
                            repository.getStorageConfig(), name == null ? "gui" : name);
                    return new ExportResult(result.getFileName(), result.getFileSha256(), counts(result.getTableCounts()),
                            result.getSkippedTables());
                });
            }

            @Override public CompletableFuture<List<String>> list() {
                return operations.storageTask(() -> {
                    List<String> names = new java.util.ArrayList<>();
                    for (com.guild.persistence.snapshot.SnapshotFiles.Info entry : storageManagement.listSnapshots()) {
                        if (names.size() == 250) break;
                        names.add(entry.getName());
                    }
                    return names;
                });
            }

            @Override public CompletableFuture<Preview> preview(String fileName) {
                return operations.storageTask(() -> {
                    com.guild.persistence.StorageConfig live = repository.getStorageConfig();
                    com.guild.persistence.snapshot.SnapshotPreview result = restoreTarget == null
                            ? storageManagement.previewSqliteRestore(live, restoreName(fileName), fileName)
                            : storageManagement.preview(live, restoreTarget, fileName);
                    return new Preview(result.isLoadable(), result.getDigest(), counts(result.getDocumentCounts()),
                            result.getConflicts(), result.getWarnings());
                });
            }

            @Override public CompletableFuture<ImportResult> importSnapshot(String fileName, String expectedDigest) {
                if (expectedDigest == null || !expectedDigest.matches("[0-9a-f]{64}")) {
                    CompletableFuture<ImportResult> failed = new CompletableFuture<>();
                    failed.completeExceptionally(new GuildServiceException("请先完成导入预检。"));
                    return failed;
                }
                return operations.storageTask(() -> {
                    com.guild.persistence.StorageConfig live = repository.getStorageConfig();
                    com.guild.persistence.snapshot.SnapshotImportResult result = restoreTarget == null
                            ? storageManagement.importSqliteRestore(live, restoreName(fileName), fileName, expectedDigest)
                            : storageManagement.importSnapshot(live, restoreTarget, fileName, expectedDigest);
                    List<String> warnings = new java.util.ArrayList<>(result.getWarnings());
                    warnings.add(restoreTarget == null ? "SQLite 独立恢复库：snapshots/restore/" + restoreName(fileName) + ".db"
                            : "已写入配置的独立目标库");
                    return new ImportResult(result.getDigest(), counts(result.getLoadedCounts()), warnings);
                });
            }
        };
    }

    private static String restoreName(String fileName) {
        java.util.UUID key = java.util.UUID.nameUUIDFromBytes(fileName.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return "sg-" + key.toString().replace("-", "").substring(0, 24);
    }

    private static List<String> counts(java.util.Map<String, Long> values) {
        List<String> lines = new java.util.ArrayList<>();
        values.forEach((table, count) -> lines.add(table + " · " + count));
        return lines;
    }
    private void handleStorageCommand(org.bukkit.command.CommandSender sender, String[] args) {
        com.guild.persistence.StorageConfig live = repository.getStorageConfig();
        String action = args.length > 2 ? args[2].toLowerCase(java.util.Locale.ROOT) : "status";
        com.guild.persistence.StorageConfig target = restoreTarget;
        switch (action) {
            case "status":
                adminResult(sender, "storage", operations.storageTask(() -> storageManagement.status(live)),
                        com.guild.persistence.snapshot.SnapshotStorageStatus::summary);
                return;
            case "export": {
                String name = args.length > 3 ? args[3] : "manual";
                adminResult(sender, "storage", operations.storageTask(() -> storageManagement.export(live, name)),
                        com.guild.persistence.snapshot.SnapshotExportResult::summary);
                return;
            }
            case "preview":
                if (args.length == 5) {
                    adminResult(sender, "storage", operations.storageTask(() -> storageManagement.previewSqliteRestore(live, args[4], args[3])),
                            result -> describeStoragePreview(sender, "snapshots/restore/" + args[4] + ".db", result));
                    return;
                }
                if (args.length == 4 && target != null) {
                    adminResult(sender, "storage", operations.storageTask(() -> storageManagement.preview(live, target, args[3])),
                            result -> describeStoragePreview(sender, target.describe(), result));
                    return;
                }
                break;
            case "import":
                if (!(sender instanceof org.bukkit.command.ConsoleCommandSender)) {
                    sender.sendMessage("导入需使用受信控制台，或从管理面板确认独立目标。");
                    return;
                }
                if (args.length == 6 && args[5].matches("[0-9a-f]{64}")) {
                    adminResult(sender, "storage", operations.storageTask(() -> storageManagement.importSqliteRestore(live, args[4], args[3], args[5])),
                            result -> "已导入独立恢复库 " + args[4] + "，共 " + result.getTotalRows() + " 行。备份后修改存储配置并重启以切换。");
                    return;
                }
                if (args.length == 5 && target != null && args[4].matches("[0-9a-f]{64}")) {
                    adminResult(sender, "storage", operations.storageTask(() -> storageManagement.importSnapshot(live, target, args[3], args[4])),
                            result -> "已导入已配置的独立目标库，共 " + result.getTotalRows() + " 行。核对后重启以切换。");
                    return;
                }
                break;
            default: break;
        }
        sender.sendMessage("/sodaguild admin storage status | export [名称]");
        String destination = target == null ? " <恢复库名>" : " [恢复库名]";
        sender.sendMessage("/sodaguild admin storage preview <快照.yml>" + destination);
        sender.sendMessage("/sodaguild admin storage import <快照.yml>" + destination + " <SHA-256>");
    }

    private static String describeStoragePreview(org.bukkit.command.CommandSender sender, String destination,
            com.guild.persistence.snapshot.SnapshotPreview preview) {
        sender.sendMessage("恢复目标 " + destination + "，快照插件版本 " + preview.getProductVersion());
        sender.sendMessage("快照行数 " + String.join("，", counts(preview.getDocumentCounts())));
        preview.getConflicts().stream().limit(10).forEach(conflict -> sender.sendMessage("冲突 · " + conflict));
        preview.getWarnings().stream().limit(10).forEach(warning -> sender.sendMessage("提示 · " + warning));
        return preview.summary() + " · SHA-256 " + preview.getDigest();
    }
    private void handleActivityReport(org.bukkit.command.CommandSender sender, String[] args) {
        if (args.length < 3 || args.length > 4) {
            sender.sendMessage("用法: /sodaguild admin activity <玩家UUID> [日期 YYYY-MM-DD]");
            return;
        }
        try {
            java.util.UUID playerId = java.util.UUID.fromString(args[2]);
            java.time.LocalDate day = args.length == 4 ? java.time.LocalDate.parse(args[3])
                    : java.time.LocalDate.now(activity == null ? java.time.ZoneId.of("Asia/Shanghai") : activity.getSettings().getZone());
            com.guild.persistence.GuildActivityRepository ledger = new com.guild.persistence.GuildActivityRepository(repository.getDataSource());
            adminResult(sender, "reconcile", operations.storageTask(() -> ledger.listRewardItems(playerId, day)), items -> {
                int count = 0;
                for (com.guild.persistence.ActivityRewardItem item : items) {
                    if (count++ >= 20) break;
                    sender.sendMessage(item.getType() + " · " + item.getState());
                }
                return "奖励记录 " + items.size() + " 项（最多显示 20 项）。";
            });
        } catch (IllegalArgumentException | java.time.DateTimeException invalid) {
            sender.sendMessage("无效的玩家 UUID 或日期。");
        }
    }

    private <T> void adminResult(org.bukkit.command.CommandSender sender, String node, CompletableFuture<T> future,
            java.util.function.Function<T, String> format) {
        future.whenComplete((result, failure) -> {
            if (!isEnabled()) return;
            Runnable reply = () -> {
                if (!allowedAdmin(sender, node)) return;
                if (failure == null) {
                    sender.sendMessage(format.apply(result));
                } else {
                    Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
                    sender.sendMessage(cause instanceof GuildServiceException ? cause.getMessage() : "SodaGuild 管理操作未完成，请查看控制台。");
                    getLogger().warning("管理操作未完成: " + cause.getClass().getSimpleName());
                }
            };
            if (Bukkit.isPrimaryThread()) reply.run();
            else getServer().getScheduler().runTask(this, reply);
        });
    }
    private void registerPlaceholderExpansion() {
        if (!getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) return;
        GuildPlaceholderExpansion expansion = new GuildPlaceholderExpansion(service, economy, upgradeRules, displaySnapshots,
                getDescription().getVersion());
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

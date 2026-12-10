package com.guild.bukkit.service;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;
import com.guild.core.GuildPermissionKey;
import com.guild.core.GuildRole;
import com.guild.core.MemberTitle;
import com.guild.persistence.PlayerSettings;
import com.guild.persistence.IntegrityReport;
import com.guild.persistence.PersistenceException.CommitUncertainException;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Serializes all command-originated JDBC writes onto one non-Bukkit thread.
 *
 * A guild is reserved while its write is in flight. This intentionally rejects a
 * competing mutable command instead of building a second stale aggregate snapshot
 * that could overwrite the first committed change. Cache publication only happens
 * on the primary thread after the repository transaction succeeds.
 */
public final class AsyncGuildOperations implements AutoCloseable {
    private static final long SHUTDOWN_TIMEOUT_SECONDS = 2L;
    private final BukkitGuildService service;
    private final GuildRepository repository;
    private final GuildValidationPolicy validationPolicy;
    private final ExecutorService writer;
    private final BooleanSupplier primaryThread;
    private final BooleanSupplier enabled;
    private final Consumer<Runnable> schedule;
    private final BiConsumer<Runnable, Long> scheduleLater;
    private final Logger logger;
    private final Set<Long> pendingGuildIds = ConcurrentHashMap.newKeySet();
    private final Set<UUID> pendingCreateOwners = ConcurrentHashMap.newKeySet();
    private final Set<Delivery> deliveries = ConcurrentHashMap.newKeySet();
    private final Set<Long> staleGuilds = ConcurrentHashMap.newKeySet();
    private final AtomicInteger pendingSettlements = new AtomicInteger();
    private final Map<Long, ExperienceContributionBatch> pendingExperience = new HashMap<Long, ExperienceContributionBatch>();
    private final AtomicBoolean experienceFlushScheduled = new AtomicBoolean();
    private final CompletableFuture<Void> stopped = new CompletableFuture<Void>();
    private volatile PlayerSettingsService playerSettings;
    private volatile boolean closed;
    private volatile boolean shutdownDrainFinished;
    private boolean repositoryOpened;

    public AsyncGuildOperations(JavaPlugin plugin, BukkitGuildService service, GuildRepository repository) {
        this(plugin, service, repository, GuildValidationPolicy.coreLimits());
    }

    public AsyncGuildOperations(JavaPlugin plugin, BukkitGuildService service, GuildRepository repository,
                                GuildValidationPolicy validationPolicy) {
        this(service, repository, validationPolicy, org.bukkit.Bukkit::isPrimaryThread, plugin::isEnabled,
                task -> plugin.getServer().getScheduler().runTask(plugin, task),
                (task, delay) -> plugin.getServer().getScheduler().runTaskLater(plugin, task, delay.longValue()),
                plugin.getLogger());
    }

    AsyncGuildOperations(BukkitGuildService service, GuildRepository repository, GuildValidationPolicy validationPolicy,
                         BooleanSupplier primaryThread, BooleanSupplier enabled, Consumer<Runnable> schedule,
                         BiConsumer<Runnable, Long> scheduleLater, Logger logger) {
        this.primaryThread = primaryThread;
        this.enabled = enabled;
        this.schedule = schedule;
        this.scheduleLater = scheduleLater;
        this.logger = logger;
        this.service = service;
        this.repository = repository;
        this.validationPolicy = validationPolicy;
        this.writer = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "Guild-Database-Writer");
                thread.setDaemon(true);
                return thread;
            }
        });
    }

    /** Opens, migrates and loads the repository on the dedicated database thread. */
    public CompletableFuture<List<Guild>> openAndLoad() {
        ensureOpen();
        final CompletableFuture<List<Guild>> future = new CompletableFuture<List<Guild>>();
        try {
            writer.submit(new Runnable() {
                @Override public void run() {
                    try {
                        repository.open();
                        repositoryOpened = true;
                        if (repository instanceof JdbcGuildRepositoryAdapter) {
                            playerSettings = new PlayerSettingsService(((JdbcGuildRepositoryAdapter) repository).getPlayerSettingsRepository());
                        }
                        final List<Guild> loaded = repository.loadAll();
                        completeStartup(future, loaded, null);
                    } catch (Throwable exception) {
                        completeStartup(future, null, asServiceFailure(exception));
                    }
                }
            });
        } catch (Throwable exception) {
            future.completeExceptionally(asServiceFailure(exception));
        }
        return future;
    }

    public CompletableFuture<GuildView> create(final UUID ownerId, final String name) {
        ensureOpen();
        final Guild unsaved = service.prepareCreate(ownerId, name);
        if (!pendingCreateOwners.add(ownerId)) {
            throw pending();
        }
        return submit(new Callable<Guild>() {
            @Override public Guild call() throws Exception {
                return repository.create(unsaved);
            }
        }, new MainWork<Guild, GuildView>() {
            @Override public GuildView publish(Guild stored) {
                service.publishCreated(stored);
                return service.findById(stored.getId().value()).orElseThrow(() -> new GuildServiceException("公会缓存发布失败。"));
            }
        }, new Release() {
            @Override public void release() { pendingCreateOwners.remove(ownerId); }
        });
    }

    public CompletableFuture<Void> rename(final long guildId, final String name) {
        validationPolicy.validateGuildName(new GuildName(name));
        final Guild changed = service.snapshotGuild(guildId);
        changed.rename(name);
        return saveRename(guildId, changed);
    }

    public CompletableFuture<Void> setTag(final long guildId, final String tag) {
        validationPolicy.validateTag(tag);
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) { guild.setTag(tag); }
        });
    }

    /** Sets or clears (empty) the independent tag color; persisted through the same copy/save path. */
    public CompletableFuture<Void> setTagColor(final long guildId, final String color) {
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) { guild.setTagColor(color); }
        });
    }

    public CompletableFuture<Void> setMotd(final long guildId, final String motd) {
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) { guild.setMotd(motd); }
        });
    }

    public CompletableFuture<Void> join(final UUID playerId, final long guildId, final boolean publicOnly) {
        service.assertPlayerHasNoGuild(playerId);
        final Guild changed = service.snapshotGuild(guildId);
        if (publicOnly && !changed.isPublicGuild()) {
            throw new GuildServiceException("该公会不是公开公会，需要邀请才能加入。");
        }
        service.assertHasMemberCapacity(changed);
        changed.addMember(playerId);
        return saveChanged(guildId, changed, new Runnable() {
            @Override public void run() { service.clearPendingForJoinedPlayer(playerId); }
        });
    }

    public CompletableFuture<GuildView> acceptInvite(final UUID playerId) {
        final RequestRegistry.PendingEntry invitation = service.invitedEntry(playerId);
        final long guildId = invitation.getGuildId();
        service.assertPlayerHasNoGuild(playerId);
        final Guild changed = service.snapshotGuild(guildId);
        service.assertHasMemberCapacity(changed);
        changed.addMember(playerId);
        reserveGuild(guildId);
        return submit(new Callable<Guild>() {
            @Override public Guild call() throws Exception {
                repository.save(changed);
                return changed;
            }
        }, new MainWork<Guild, GuildView>() {
            @Override public GuildView publish(Guild ignored) {
                service.publishReplacement(changed);
                service.clearPendingForJoinedPlayer(playerId);
                return service.findById(guildId).orElseThrow(() -> new GuildServiceException("公会缓存发布失败。"));
            }
        }, releaseGuild(guildId), null, guildId);
    }

    /** Accepts a transient ID-scoped join request through the sole JDBC writer. */
    public CompletableFuture<GuildView> acceptJoinRequest(final long guildId, final UUID playerId) {
        service.requestedEntry(guildId, playerId);
        service.assertPlayerHasNoGuild(playerId);
        final Guild changed = service.snapshotGuild(guildId);
        service.assertHasMemberCapacity(changed);
        changed.addMember(playerId);
        reserveGuild(guildId);
        return submit(new Callable<Guild>() {
            @Override public Guild call() throws Exception {
                repository.save(changed);
                return changed;
            }
        }, new MainWork<Guild, GuildView>() {
            @Override public GuildView publish(Guild ignored) {
                service.publishReplacement(changed);
                service.clearPendingForJoinedPlayer(playerId);
                return service.findById(guildId).orElseThrow(() -> new GuildServiceException("公会缓存发布失败。"));
            }
        }, releaseGuild(guildId), null, guildId);
    }

    public CompletableFuture<Void> leave(final UUID playerId) {
        GuildView guild = service.findByMember(playerId).orElseThrow(() -> new GuildServiceException("你还没有加入公会。"));
        final Guild changed = service.snapshotGuild(guild.getId());
        if (changed.getOwnerId().equals(playerId)) {
            throw new GuildServiceException("会长不能直接退出，请先转让会长或解散公会。");
        }
        changed.removeMember(playerId);
        return saveChanged(guild.getId(), changed);
    }

    public CompletableFuture<Void> kick(final long guildId, final UUID playerId) {
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) {
                if (guild.getOwnerId().equals(playerId)) {
                    throw new GuildServiceException("不能踢出会长。");
                }
                guild.removeMember(playerId);
            }
        });
    }

    public CompletableFuture<Void> changeRole(final long guildId, final UUID playerId, final GuildRole role) {
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) { guild.changeMemberRole(playerId, role); }
        });
    }

    public CompletableFuture<Void> transferOwnership(final long guildId, final UUID playerId) {
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) { guild.transferOwnership(playerId); }
        });
    }

    public CompletableFuture<Void> disband(final long guildId) {
        service.snapshotGuild(guildId);
        reserveGuild(guildId);
        return submit(new Callable<Void>() {
            @Override public Void call() throws Exception {
                repository.delete(new GuildId(guildId));
                return null;
            }
        }, new MainWork<Void, Void>() {
            @Override public Void publish(Void ignored) {
                service.publishDeleted(guildId);
                return null;
            }
        }, releaseGuild(guildId), null, guildId);
    }

    public CompletableFuture<Void> setTitle(final long guildId, final UUID playerId, final MemberTitle title) {
        validationPolicy.validateTitle(title);
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) { guild.setMemberTitle(playerId, title); }
        });
    }

    public CompletableFuture<Void> setNickname(final long guildId, final UUID playerId, final String nickname) {
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) { guild.setMemberNickname(playerId, nickname); }
        });
    }

    public CompletableFuture<Void> setPublic(long guildId, boolean value) {
        return saveChanged(guildId, guild -> guild.setPublic(value));
    }

    public CompletableFuture<PlayerSettings> loadPlayerSettings(UUID playerId) {
        ensureSettingsAvailable();
        return submit(() -> playerSettings.getOrLoadOnDatabaseThread(playerId), result -> result, noopRelease());
    }

    public PlayerSettings cachedPlayerSettings(UUID playerId) {
        requirePrimaryThread();
        return playerSettings == null ? new PlayerSettings(playerId, true, true) : playerSettings.getCachedOrDefault(playerId);
    }

    /** Toggles a player preference through the serial database writer and refreshes the in-memory cache. */
    public CompletableFuture<PlayerSettings> togglePlayerSetting(final UUID playerId, final PlayerSettingsService.Preference preference) {
        ensureSettingsAvailable();
        return submit(new Callable<PlayerSettings>() {
            @Override public PlayerSettings call() {
                return playerSettings.toggleOnDatabaseThread(playerId, preference);
            }
        }, new MainWork<PlayerSettings, PlayerSettings>() {
            @Override public PlayerSettings publish(PlayerSettings result) { return result; }
        }, noopRelease());
    }

    /** Reads invite preference off-thread; the value is cached after the first lookup. */
    public CompletableFuture<Boolean> acceptsGuildInvites(final UUID playerId) {
        ensureSettingsAvailable();
        return submit(new Callable<Boolean>() {
            @Override public Boolean call() {
                return Boolean.valueOf(playerSettings.getOrLoadOnDatabaseThread(playerId).isGuildInvites());
            }
        }, new MainWork<Boolean, Boolean>() {
            @Override public Boolean publish(Boolean result) { return result; }
        }, noopRelease());
    }

    /** Resolves notification recipients off-thread while retaining settings in the preference cache. */
    public CompletableFuture<List<UUID>> notificationRecipients(final List<UUID> candidates) {
        ensureSettingsAvailable();
        final List<UUID> requested = candidates == null ? new ArrayList<UUID>() : new ArrayList<UUID>(candidates);
        return submit(new Callable<List<UUID>>() {
            @Override public List<UUID> call() {
                return playerSettings.notificationRecipientsOnDatabaseThread(requested);
            }
        }, new MainWork<List<UUID>, List<UUID>>() {
            @Override public List<UUID> publish(List<UUID> result) { return result; }
        }, noopRelease());
    }

    /** Queues storage-only work; completion can run on the writer and must not call Bukkit. */
    public <T> CompletableFuture<T> storageTask(Callable<T> work) {
        requirePrimaryThread();
        CompletableFuture<T> result = new CompletableFuture<T>();
        if (closed) {
            result.completeExceptionally(new GuildServiceException("公会服务正在关闭。"));
            return result;
        }
        try {
            writer.execute(() -> {
                try {
                    result.complete(work.call());
                } catch (Exception failure) {
                    result.completeExceptionally(failure);
                }
            });
        } catch (RuntimeException failure) {
            result.completeExceptionally(failure);
        }
        return result;
    }

    /** Lets automatic settlements defer while another write is publishing the same guild. */
    public boolean hasPendingGuildWrite(long guildId) {
        requirePrimaryThread();
        return pendingGuildIds.contains(Long.valueOf(guildId));
    }

    /** Performs a storage change with the same reservation and cache publication as built-in writes. */
    public CompletableFuture<Guild> managedStorageChange(long guildId, Callable<Guild> work, boolean deleted) {
        return managedStorageChange(guildId, work, deleted, Function.identity());
    }

    public <T> CompletableFuture<T> managedStorageChange(long guildId, Callable<T> work, boolean deleted,
                                                         Function<T, Guild> snapshot) {
        service.snapshotGuild(guildId);
        reserveGuild(guildId);
        return submit(work, result -> {
            if (deleted) {
                service.publishDeleted(guildId);
            } else {
                Guild stored = snapshot.apply(result);
                if (stored != null) service.publishReplacement(stored);
            }
            return result;
        }, releaseGuild(guildId), null, guildId);
    }

    public CompletableFuture<Void> flushStorage() {
        ensureOpen();
        flushPendingExperience();
        return submit(() -> {
            repository.flush();
            return null;
        }, ignored -> null, noopRelease());
    }

    /** Runs a reporting-only database integrity check on the serial database writer. */
    public CompletableFuture<IntegrityReport> inspectDatabase() {
        ensureOpen();
        if (!(repository instanceof JdbcGuildRepositoryAdapter)) {
            throw new GuildServiceException("当前存储不支持数据库诊断。");
        }
        return submit(new Callable<IntegrityReport>() {
            @Override public IntegrityReport call() {
                return ((JdbcGuildRepositoryAdapter) repository).inspectDatabase();
            }
        }, new MainWork<IntegrityReport, IntegrityReport>() {
            @Override public IntegrityReport publish(IntegrityReport report) { return report; }
        }, noopRelease());
    }

    public CompletableFuture<Void> setTitleText(final long guildId, final UUID playerId, final String text) {
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) {
                com.guild.core.GuildMember member = guild.getMember(playerId);
                if (member == null) throw new GuildServiceException("该玩家不在此公会。");
                MemberTitle title = MemberTitle.of(text, member.getCustomTitle().getFormatting());
                validationPolicy.validateTitle(title);
                guild.setMemberTitle(playerId, title);
            }
        });
    }

    public CompletableFuture<Void> setTitleFormatting(final long guildId, final UUID playerId, final String formatting) {
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) {
                com.guild.core.GuildMember member = guild.getMember(playerId);
                if (member == null) throw new GuildServiceException("该玩家不在此公会。");
                guild.setMemberTitle(playerId, MemberTitle.of(member.getCustomTitle().getCustomText(), formatting));
            }
        });
    }

    public CompletableFuture<Void> setMuted(final long guildId, final UUID playerId, final boolean muted) {
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) { guild.setMemberMuted(playerId, muted); }
        });
    }

    public CompletableFuture<Void> setPermissionMinimumRole(final long guildId, final GuildPermissionKey key, final GuildRole role) {
        return saveChanged(guildId, new GuildChange() {
            @Override public void apply(Guild guild) { guild.setPermissionMinimumRole(key, role); }
        });
    }

    public CompletableFuture<Long> deposit(long guildId, UUID actorId, long amount, String reason) {
        validateBankChange(guildId, amount);
        reserveGuild(guildId);
        return submitBankChange(guildId, actorId, amount, reason);
    }

    public CompletableFuture<Long> withdraw(long guildId, UUID actorId, long amount, String reason) {
        validateBankChange(guildId, amount);
        reserveGuild(guildId);
        return submitBankChange(guildId, actorId, -amount, reason);
    }

    public CompletableFuture<Long> deposit(long guildId, UUID actorId, long amount, EconomyGateway economy) {
        validateBankChange(guildId, amount);
        return chargeAndPersist(guildId, actorId, amount, economy, "player_deposit",
                () -> deposit(guildId, actorId, amount, "player_deposit"));
    }

    public CompletableFuture<Long> withdraw(long guildId, UUID actorId, long amount, EconomyGateway economy) {
        requireEconomy(economy);
        if (actorId == null) {
            throw new IllegalArgumentException("需要有效的取款玩家。");
        }
        validateBankChange(guildId, amount);
        reserveGuild(guildId);
        CompletableFuture<Long> persisted = submitBankChange(guildId, actorId, -amount, "player_withdraw", noopRelease());
        CompletableFuture<Long> settled = persisted.handle((balance, failure) -> {
            if (commitUncertain(failure)) {
                throw reconciliationRequired("核实公会银行扣款", guildId, actorId, amount, failure);
            }
            if (failure != null) {
                throw new CompletionException(failure);
            }
            return balance;
        }).thenCompose(balance -> {
            if (!primaryThread.getAsBoolean()) {
                return reconciliationFailure("发放取款", guildId, actorId, amount, null);
            }
            try {
                if (economy.deposit(actorId, amount)) {
                    return CompletableFuture.completedFuture(balance);
                }
            } catch (RuntimeException failure) {
                // The provider may have applied the payout before throwing. Its outcome is unknown.
                return reconciliationFailure("核实取款入账", guildId, actorId, amount, failure);
            }
            // The provider explicitly declined the payout. Restore the bank amount once.
            return submitBankChange(guildId, actorId, amount, "withdraw_compensation", noopRelease()).handle((restoredBalance, failure) -> {
                if (failure != null) {
                    throw reconciliationRequired("恢复公会银行扣款", guildId, actorId, amount, failure);
                }
                throw new GuildServiceException("Vault 入账失败，取款金额已退回公会银行。");
            });
        });
        return trackSettlement(settled.whenComplete((result, failure) -> pendingGuildIds.remove(Long.valueOf(guildId))));
    }

    public CompletableFuture<Void> upgrade(long guildId, GuildUpgradeRules rules) {
        return submitUpgrade(guildId, prepareUpgrade(guildId, rules)).thenApply(ignored -> null);
    }

    /** Shared command and integration flow for a paid upgrade. */
    public CompletableFuture<GuildView> upgrade(long guildId, UUID actorId, GuildUpgradeRules rules, EconomyGateway economy) {
        Guild changed = prepareUpgrade(guildId, rules);
        return chargeAndPersist(guildId, actorId, rules.getMoneyCost(), economy, "guild_upgrade",
                () -> submitUpgrade(guildId, changed));
    }

    private Guild prepareUpgrade(long guildId, GuildUpgradeRules rules) {
        ensureOpen();
        Guild guild = service.snapshotGuild(guildId);
        guild.setExperience(rules.experienceAfterUpgrade(guild.getLevel(), guild.getExperience()));
        guild.setLevel(guild.getLevel() + 1);
        return guild;
    }

    private CompletableFuture<GuildView> submitUpgrade(long guildId, Guild changed) {
        final GuildView result = GuildView.from(changed);
        reserveGuild(guildId);
        return submit(() -> {
            repository.save(changed);
            return result;
        }, stored -> {
            service.publishReplacement(changed);
            return stored;
        }, releaseGuild(guildId), Function.identity(), guildId);
    }

    private <T> CompletableFuture<T> chargeAndPersist(long guildId, UUID actorId, long amount, EconomyGateway economy,
                                                       String operation, Supplier<CompletableFuture<T>> persist) {
        if (amount == 0L) {
            return exposeSettlement(persist.get());
        }
        if (actorId == null) {
            throw new IllegalArgumentException("需要有效的付款玩家。");
        }
        requireEconomy(economy);
        assertGuildWritable(guildId);
        final boolean charged;
        try {
            charged = economy.withdraw(actorId, amount);
        } catch (RuntimeException failure) {
            throw reconciliationRequired("核实 " + operation + " 扣款", guildId, actorId, amount, failure);
        }
        if (!charged) {
            throw new GuildServiceException("Vault 扣款失败。");
        }
        CompletableFuture<T> persisted;
        try {
            persisted = persist.get();
        } catch (RuntimeException failure) {
            refundCharge(economy, operation, guildId, actorId, amount, failure);
            throw failure;
        }
        return trackSettlement(persisted.handle((result, failure) -> {
            if (commitUncertain(failure)) {
                throw reconciliationRequired("核实 " + operation + " 写入结果", guildId, actorId, amount, failure);
            }
            if (failure != null) {
                refundCharge(economy, operation, guildId, actorId, amount, failure);
                throw new CompletionException(failure);
            }
            return result;
        }));
    }

    private void requireEconomy(EconomyGateway economy) {
        if (!economy.isAvailable()) {
            throw new GuildServiceException("经济系统不可用。");
        }
    }

    private <T> CompletableFuture<T> trackSettlement(CompletableFuture<T> settled) {
        pendingSettlements.incrementAndGet();
        return exposeSettlement(settled.whenComplete((result, failure) -> pendingSettlements.decrementAndGet()));
    }

    private <T> CompletableFuture<T> exposeSettlement(CompletableFuture<T> settled) {
        CompletableFuture<T> exposed = new CompletableFuture<T>();
        settled.whenComplete((result, failure) -> {
            Runnable complete = () -> {
                if (failure == null) {
                    exposed.complete(result);
                } else {
                    exposed.completeExceptionally(failure);
                }
            };
            if (closed && primaryThread.getAsBoolean()) {
                CompletableFuture.runAsync(complete);
            } else {
                complete.run();
            }
        });
        return exposed;
    }

    private void refundCharge(EconomyGateway economy, String operation, long guildId, UUID actorId, long amount, Throwable failure) {
        if (primaryThread.getAsBoolean()) {
            try {
                if (economy.deposit(actorId, amount)) {
                    return;
                }
            } catch (RuntimeException refundFailure) {
                failure.addSuppressed(refundFailure);
            }
        }
        throw reconciliationRequired("退款 " + operation, guildId, actorId, amount, failure);
    }

    private <T> CompletableFuture<T> reconciliationFailure(String action, long guildId, UUID actorId, long amount, Throwable failure) {
        CompletableFuture<T> result = new CompletableFuture<T>();
        result.completeExceptionally(reconciliationRequired(action, guildId, actorId, amount, failure));
        return result;
    }

    private GuildServiceException reconciliationRequired(String action, long guildId, UUID actorId, long amount, Throwable failure) {
        logger.severe("Vault 结算需要人工核对: " + action + ", guild_id=" + guildId
                + ", player=" + actorId + ", amount=" + amount + failureType(failure));
        return new GuildServiceException("Vault 结算需要管理员核对，请勿重复提交。", failure);
    }

    /**
     * Queues experience from a synchronous Bukkit event. The call only updates a
     * main-thread accumulator; a later writer task performs one ID-scoped JDBC
     * transaction for the guild and all participating members.
     */
    public void addExperience(UUID playerId, long amount) {
        ensureOpen();
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        if (amount <= 0L) {
            throw new IllegalArgumentException("amount must be positive");
        }
        GuildView guild = service.findByMember(playerId).orElse(null);
        if (guild == null) {
            return;
        }
        synchronized (pendingExperience) {
            pendingExperience.computeIfAbsent(Long.valueOf(guild.getId()), ExperienceContributionBatch::new).add(playerId, amount);
        }
        scheduleExperienceFlush(20L);
    }

    public void flushPendingExperience() {
        requirePrimaryThread();
        experienceFlushScheduled.set(false);
        if (closed) {
            return;
        }
        boolean deferred = false;
        for (ExperienceContributionBatch batch : drainExperience()) {
            long guildId = batch.getGuildId();
            if (!service.findById(guildId).isPresent()) {
                continue;
            }
            if (staleGuilds.contains(Long.valueOf(guildId))) {
                mergePendingExperience(batch);
                continue;
            }
            if (!pendingGuildIds.add(Long.valueOf(guildId))) {
                mergePendingExperience(batch);
                deferred = true;
                continue;
            }
            submit(() -> {
                try {
                    return repository.addExperience(new GuildId(guildId), batch.getContributions());
                } catch (Exception failure) {
                    if (!commitUncertain(failure)) {
                        mergePendingExperience(batch);
                        logger.warning("公会经验批次写入失败，已保留待重试，guild_id=" + guildId + failureType(failure));
                    }
                    throw failure;
                }
            }, stored -> {
                service.publishReplacement(stored);
                return null;
            }, releaseGuild(guildId), stored -> null, guildId).whenComplete((ignored, failure) -> {
                if (failure != null) {
                    scheduleExperienceFlush(20L);
                }
            });
        }
        if (deferred) {
            scheduleExperienceFlush(1L);
        }
    }

    private List<ExperienceContributionBatch> drainExperience() {
        synchronized (pendingExperience) {
            List<ExperienceContributionBatch> batches = new ArrayList<ExperienceContributionBatch>(pendingExperience.values());
            pendingExperience.clear();
            return batches;
        }
    }

    private void mergePendingExperience(ExperienceContributionBatch batch) {
        synchronized (pendingExperience) {
            pendingExperience.merge(Long.valueOf(batch.getGuildId()), batch, (pending, additional) -> {
                pending.merge(additional);
                return pending;
            });
        }
    }

    private void scheduleExperienceFlush(long delayTicks) {
        if (closed || !experienceFlushScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            scheduleLater.accept(this::flushPendingExperience, Long.valueOf(delayTicks));
        } catch (RuntimeException failure) {
            experienceFlushScheduled.set(false);
            logger.log(Level.WARNING, "无法调度公会经验写入，待写入批次已保留。", failure);
        }
    }

    private CompletableFuture<Void> saveRename(final long guildId, final Guild changed) {
        reserveGuild(guildId);
        return submit(new Callable<Void>() {
            @Override public Void call() throws Exception {
                repository.rename(new GuildId(guildId), changed.getName());
                return null;
            }
        }, new MainWork<Void, Void>() {
            @Override public Void publish(Void ignored) {
                service.publishReplacement(changed);
                return null;
            }
        }, releaseGuild(guildId), null, guildId);
    }

    private CompletableFuture<Void> saveChanged(final long guildId, final GuildChange change) {
        final Guild changed = service.snapshotGuild(guildId);
        change.apply(changed);
        return saveChanged(guildId, changed);
    }

    private CompletableFuture<Void> saveChanged(final long guildId, final Guild changed) {
        return saveChanged(guildId, changed, null);
    }

    private CompletableFuture<Void> saveChanged(final long guildId, final Guild changed, final Runnable afterPublish) {
        reserveGuild(guildId);
        return submit(new Callable<Void>() {
            @Override public Void call() throws Exception {
                repository.save(changed);
                return null;
            }
        }, new MainWork<Void, Void>() {
            @Override public Void publish(Void ignored) {
                service.publishReplacement(changed);
                if (afterPublish != null) afterPublish.run();
                return null;
            }
        }, releaseGuild(guildId), null, guildId);
    }

    private void validateBankChange(long guildId, long amount) {
        ensureOpen();
        if (amount <= 0L) {
            throw new GuildServiceException("金额必须大于 0。");
        }
        if (!service.findById(guildId).isPresent()) {
            throw new GuildServiceException("找不到该公会。");
        }
    }

    private CompletableFuture<Long> submitBankChange(long guildId, UUID actorId, long amount, String reason) {
        return submitBankChange(guildId, actorId, amount, reason, releaseGuild(guildId));
    }

    private CompletableFuture<Long> submitBankChange(long guildId, UUID actorId, long amount, String reason, Release release) {
        return submit(() -> {
            try {
                return Long.valueOf(repository.applyBankChange(new GuildId(guildId), amount, actorId, reason));
            } catch (IllegalArgumentException failure) {
                String message = amount < 0L ? "公会银行余额不足或无法取款。" : "该金额无法存入公会银行。";
                throw new GuildServiceException(message, failure);
            }
        }, balance -> {
            service.publishBankBalance(guildId, balance.longValue());
            return balance;
        }, release, Function.identity(), guildId);
    }

    private void assertGuildWritable(long guildId) {
        if (staleGuilds.contains(Long.valueOf(guildId))) {
            throw new GuildServiceException("公会缓存需要重新加载，请联系管理员。");
        }
        if (pendingGuildIds.contains(Long.valueOf(guildId))) {
            throw pending();
        }
    }

    private void reserveGuild(long guildId) {
        ensureOpen();
        assertGuildWritable(guildId);
        pendingGuildIds.add(Long.valueOf(guildId));
    }

    private Release releaseGuild(final long guildId) {
        return new Release() {
            @Override public void release() { pendingGuildIds.remove(Long.valueOf(guildId)); }
        };
    }

    private GuildServiceException pending() {
        return new GuildServiceException("该公会操作正在保存，请稍后重试。");
    }

    private Release noopRelease() {
        return new Release() {
            @Override public void release() { }
        };
    }

    private void ensureSettingsAvailable() {
        ensureOpen();
        if (playerSettings == null) {
            throw new GuildServiceException("玩家设置存储尚未初始化。");
        }
    }

    private void requirePrimaryThread() {
        if (!primaryThread.getAsBoolean()) {
            throw new IllegalStateException("公会操作必须从 Bukkit 主线程发起。");
        }
    }

    private void ensureOpen() {
        requirePrimaryThread();
        if (closed || !enabled.getAsBoolean()) {
            throw new GuildServiceException("公会服务正在关闭。");
        }
    }

    /** Guards Bukkit-only UI and API event callbacks when dispatch becomes unavailable. */
    public boolean isRunningOnPrimaryThread() {
        return primaryThread.getAsBoolean() && !closed && enabled.getAsBoolean();
    }

    public boolean canDispatchGuildEvent(long guildId) {
        return isRunningOnPrimaryThread() && !staleGuilds.contains(Long.valueOf(guildId));
    }

    private <D, R> CompletableFuture<R> submit(Callable<D> databaseWork, MainWork<D, R> publish, Release release) {
        return submit(databaseWork, publish, release, null, 0L);
    }

    private <D, R> CompletableFuture<R> submit(Callable<D> databaseWork, MainWork<D, R> publish, Release release,
                                                Function<D, R> committedResult, long guildId) {
        CompletableFuture<R> future = new CompletableFuture<R>();
        try {
            writer.execute(() -> {
                final D stored;
                try {
                    stored = databaseWork.call();
                } catch (Throwable failure) {
                    if (commitUncertain(failure) && guildId > 0L) {
                        staleGuilds.add(Long.valueOf(guildId));
                        logger.severe("公会事务提交结果待核对，已暂停该公会写入，guild_id=" + guildId + failureType(failure));
                    }
                    Runnable reject = () -> {
                        release.release();
                        future.completeExceptionally(asServiceFailure(failure));
                    };
                    deliver(reject, committedResult == null ? null : reject, reject);
                    return;
                }
                Runnable unavailable = () -> {
                    if (committedResult == null) {
                        markUnpublished(guildId, null);
                        release.release();
                        future.completeExceptionally(new GuildServiceException("操作已提交，但公会服务无法发布结果。"));
                        return;
                    }
                    finishCommitted(future, stored, committedResult, release, guildId, null);
                };
                Runnable publishResult = () -> {
                    final R result;
                    try {
                        result = publish.publish(stored);
                    } catch (Throwable failure) {
                        if (committedResult == null) {
                            markUnpublished(guildId, failure);
                            release.release();
                            future.completeExceptionally(new GuildServiceException("操作已提交，但公会服务无法发布结果。", failure));
                        } else {
                            finishCommitted(future, stored, committedResult, release, guildId, failure);
                        }
                        return;
                    }
                    release.release();
                    future.complete(result);
                };
                deliver(publishResult, committedResult == null ? null : publishResult, unavailable);
            });
        } catch (RuntimeException failure) {
            release.release();
            future.completeExceptionally(asServiceFailure(failure));
        }
        return future;
    }

    private <D, R> void finishCommitted(CompletableFuture<R> future, D stored, Function<D, R> committedResult,
                                         Release release, long guildId, Throwable failure) {
        markUnpublished(guildId, failure);
        release.release();
        future.complete(committedResult.apply(stored));
    }

    private void markUnpublished(long guildId, Throwable failure) {
        if (!closed && guildId > 0L) {
            staleGuilds.add(Long.valueOf(guildId));
            logger.warning("公会事务已提交，缓存发布失败；已暂停该公会写入，guild_id=" + guildId + failureType(failure));
        }
    }

    private <T> void completeStartup(CompletableFuture<T> future, T result, Throwable failure) {
        Runnable unavailable = () -> future.completeExceptionally(failure == null
                ? new GuildServiceException("公会存储启动完成，但无法发布启动结果。") : failure);
        deliver(() -> {
            if (failure == null) {
                future.complete(result);
            } else {
                future.completeExceptionally(failure);
            }
        }, null, unavailable);
    }

    private void deliver(Runnable onPrimary, Runnable onShutdown, Runnable unavailable) {
        Delivery delivery = new Delivery(onShutdown, unavailable);
        deliveries.add(delivery);
        if (closed) {
            if (shutdownDrainFinished) {
                delivery.unavailable();
            }
            return;
        }
        try {
            if (enabled.getAsBoolean()) {
                schedule.accept(() -> {
                    if (!closed && enabled.getAsBoolean()) {
                        delivery.finish(onPrimary);
                    } else if (!closed || shutdownDrainFinished) {
                        delivery.unavailable();
                    }
                });
                return;
            }
        } catch (RuntimeException failure) {
            logger.log(Level.WARNING, "无法调度公会主线程回调。", failure);
        }
        if (!closed || shutdownDrainFinished) {
            delivery.unavailable();
        }
    }

    private boolean commitUncertain(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof CommitUncertainException) {
                return true;
            }
        }
        return false;
    }

    private String failureType(Throwable failure) {
        return failure == null ? "" : ", error=" + failure.getClass().getSimpleName();
    }

    private GuildServiceException asServiceFailure(Throwable exception) {
        if (commitUncertain(exception)) {
            return new GuildServiceException("公会存储提交结果待核对，请勿重复提交。", exception);
        }
        if (exception instanceof GuildServiceException) {
            return (GuildServiceException) exception;
        }
        return new GuildServiceException("公会数据保存失败，请联系管理员。", exception);
    }

    /**
     * Stops acceptance on the primary thread. The two waits share one deadline
     * and depend only on writer jobs. A timeout leaves the writer draining in order.
     */
    public CompletableFuture<Void> shutdown() {
        requirePrimaryThread();
        if (closed) {
            return stopped;
        }
        closed = true;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SHUTDOWN_TIMEOUT_SECONDS);
        if (pendingSettlements.get() > 0) {
            awaitWriter(writer.submit(() -> { }), deadline, "等待待结算公会事务");
        }
        for (Delivery delivery : deliveries) {
            if (delivery.onShutdown == null) {
                delivery.unavailable();
            } else {
                delivery.finish(delivery.onShutdown);
            }
        }
        shutdownDrainFinished = true;
        for (Delivery delivery : deliveries) {
            delivery.unavailable();
        }
        Future<?> closing = writer.submit(this::closeRepository);
        writer.shutdown();
        awaitWriter(closing, deadline, "写入剩余经验并关闭公会存储");
        return stopped;
    }

    private void awaitWriter(Future<?> task, long deadline, String action) {
        try {
            task.get(Math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            logger.warning("停用时等待被中断: " + action);
        } catch (TimeoutException failure) {
            logger.warning("停用等待已达到 " + SHUTDOWN_TIMEOUT_SECONDS + " 秒总预算，任务将继续在后台执行: " + action);
        } catch (ExecutionException failure) {
            logger.severe("停用时后台任务失败: " + action + failureType(failure.getCause()));
        }
    }

    private void closeRepository() {
        Throwable failure = null;
        for (ExperienceContributionBatch batch : drainExperience()) {
            try {
                repository.addExperience(new GuildId(batch.getGuildId()), batch.getContributions());
            } catch (Throwable exception) {
                logger.log(Level.SEVERE, "停用时公会经验批次写入失败，guild_id=" + batch.getGuildId()
                        + ", affected_members=" + batch.getContributions().size() + failureType(exception));
                failure = recordFailure(failure, exception);
            }
        }
        if (repositoryOpened) {
            try {
                repository.flush();
            } catch (Throwable exception) {
                logger.severe("停用时刷新公会存储失败" + failureType(exception));
                failure = recordFailure(failure, exception);
            }
        }
        try {
            repository.close();
        } catch (Throwable exception) {
            logger.severe("关闭公会存储失败" + failureType(exception));
            failure = recordFailure(failure, exception);
        }
        Throwable shutdownFailure = failure;
        CompletableFuture.runAsync(() -> {
            if (shutdownFailure == null) {
                stopped.complete(null);
            } else {
                stopped.completeExceptionally(shutdownFailure);
            }
        });
    }

    private Throwable recordFailure(Throwable first, Throwable next) {
        if (first == null) {
            return next;
        }
        if (first != next) {
            first.addSuppressed(next);
        }
        return first;
    }

    @Override
    public void close() {
        shutdown();
    }

    private final class Delivery {
        private final Runnable onShutdown;
        private final Runnable unavailable;
        private final AtomicBoolean delivered = new AtomicBoolean();

        private Delivery(Runnable onShutdown, Runnable unavailable) {
            this.onShutdown = onShutdown;
            this.unavailable = unavailable;
        }

        private void finish(Runnable action) {
            if (delivered.compareAndSet(false, true)) {
                deliveries.remove(this);
                action.run();
            }
        }

        private void unavailable() {
            finish(() -> CompletableFuture.runAsync(unavailable));
        }
    }

    private interface GuildChange {
        void apply(Guild guild);
    }

    private interface MainWork<D, R> {
        R publish(D databaseResult);
    }

    private interface Release {
        void release();
    }
}

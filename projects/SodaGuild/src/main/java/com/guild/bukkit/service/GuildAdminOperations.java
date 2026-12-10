package com.guild.bukkit.service;

import com.guild.bukkit.gui.admin.GuildAdminGateway;
import com.guild.core.Guild;
import com.guild.core.GuildMember;
import com.guild.core.GuildName;
import com.guild.core.GuildRole;
import com.guild.core.LegacyColorCodec;
import com.guild.core.MemberTitle;
import com.guild.persistence.AdminAction;
import com.guild.persistence.AdminAuditEntry;
import com.guild.persistence.AdminGuildDeleteContributor;
import com.guild.persistence.AdminPreconditionException;
import com.guild.persistence.AdminStore;
import com.guild.persistence.ActivityRewardItem;
import com.guild.persistence.ActivityRewardState;
import com.guild.persistence.AuditResult;
import com.guild.persistence.GuildActivityRepository;
import com.guild.persistence.GuildDeletionSnapshot;
import com.guild.persistence.StorageConfig;
import com.guild.persistence.snapshot.SnapshotStorageStatus;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Audited administrative writes for the server admin panel and the console commands.
 *
 * <p>Every method here runs on the Bukkit primary thread. Input validation and the
 * "value the administrator was shown" check happen synchronously, and the committed change is
 * queued on {@link AsyncGuildOperations}' single storage writer through
 * {@link AsyncGuildOperations#managedStorageChange(long, Callable, boolean)}. That entry point
 * reserves the guild, applies the repository transaction, then publishes the committed aggregate
 * to the cache and to observers such as the buff service before the returned future completes.</p>
 *
 * <p>{@link AdminStore} remains the authority: it re-checks {@code updated_at}, re-validates every
 * bound and writes the audit row inside the same transaction. Values arriving from the panel are
 * therefore never trusted on their own, and a stale confirmation page can only fail, never
 * overwrite a newer committed change.</p>
 *
 * <p>Permission nodes are intentionally not evaluated here: the command and the panel resolve the
 * administrator's server-level permission first, because a caller without it must not even be able
 * to reach a read of the admin data.</p>
 */
public final class GuildAdminOperations implements GuildAdminGateway {
    private static final int MAX_NICKNAME_CODE_POINTS = GuildMember.MAX_NICKNAME_LENGTH;
    private static final int MAX_REASON_CHARS = AdminAuditEntry.MAX_TEXT;
    private static final int RECONCILIATION_PAGE_SIZE = 20;
    private static final int RECONCILIATION_MAX_PAGE_SIZE = 50;
    private static final int RECONCILIATION_SCAN_PER_STATE = 1000;
    private static final ActivityRewardState[] RECONCILIATION_STATES = { ActivityRewardState.PENDING,
            ActivityRewardState.IN_PROGRESS, ActivityRewardState.FAILED, ActivityRewardState.UNCERTAIN };

    private final BukkitGuildService service;
    private final AsyncGuildOperations operations;
    private final AdminStore store;
    private final GuildValidationPolicy validationPolicy;
    private final int maxLevel;
    private final AdminGuildDeleteContributor deleteContributor;
    private final Logger logger;
    private volatile StorageConfig storage;
    private volatile StorageManagementService storageManagement;
    private volatile GuildActivityRepository activityRepository;

    public GuildAdminOperations(BukkitGuildService service, AsyncGuildOperations operations, AdminStore store,
                                GuildValidationPolicy validationPolicy, int maxLevel, Logger logger) {
        this(service, operations, store, validationPolicy, maxLevel, null, logger);
    }

    /**
     * @param maxLevel         configured guild level ceiling; an administrative level write above it
     *                         is refused before anything is queued.
     * @param deleteContributor optional participant that cancels pending activity rewards inside the
     *                         delete transaction; may be {@code null}.
     */
    public GuildAdminOperations(BukkitGuildService service, AsyncGuildOperations operations, AdminStore store,
                                GuildValidationPolicy validationPolicy, int maxLevel,
                                AdminGuildDeleteContributor deleteContributor, Logger logger) {
        if (service == null) {
            throw new NullPointerException("service");
        }
        if (operations == null) {
            throw new NullPointerException("operations");
        }
        if (store == null) {
            throw new NullPointerException("store");
        }
        if (validationPolicy == null) {
            throw new NullPointerException("validationPolicy");
        }
        if (maxLevel < Guild.MIN_LEVEL) {
            throw new IllegalArgumentException("maxLevel must be at least " + Guild.MIN_LEVEL);
        }
        this.service = service;
        this.operations = operations;
        this.store = store;
        this.validationPolicy = validationPolicy;
        this.maxLevel = maxLevel;
        this.deleteContributor = deleteContributor;
        this.logger = logger == null ? Logger.getLogger(GuildAdminOperations.class.getName()) : logger;
    }

    /**
     * Wires the storage surfaces the admin panel reads: the live storage configuration and the
     * service that describes it. Without them {@link #storageStatus()} keeps reporting
     * "not wired" instead of inventing a status.
     */
    public GuildAdminOperations withStorage(StorageConfig storage, StorageManagementService storageManagement) {
        this.storage = storage;
        this.storageManagement = storageManagement;
        return this;
    }

    /** Wires the activity ledger the reconciliation page reads. */
    public GuildAdminOperations withActivityLedger(GuildActivityRepository activityRepository) {
        this.activityRepository = activityRepository;
        return this;
    }

    /** Whether the audited backend can serve reads and writes right now. */
    public boolean isAvailable() {
        return store.isAvailable();
    }

    // ------------------------------------------------------------------ gateway: reads

    @Override
    public Timestamps timestamps(long guildId) {
        if (!service.findById(guildId).isPresent()) {
            return null;
        }
        Guild guild = service.snapshotGuild(guildId);
        return new Timestamps(guild.getCreatedAt(), guild.getUpdatedAt());
    }

    /** Current committed level, experience and revision of one guild. */
    public GuildView view(long guildId) {
        return service.findById(guildId).orElse(null);
    }

    // ------------------------------------------------------------------ gateway: storage and reconciliation

    @Override
    public CompletableFuture<StorageSummary> storageStatus() {
        final StorageConfig config = storage;
        final StorageManagementService management = storageManagement;
        if (config == null || management == null) {
            return GuildAdminGateway.unavailable("存储状态后端未接入");
        }
        return operations.storageTask(new Callable<StorageSummary>() {
            @Override public StorageSummary call() {
                SnapshotStorageStatus status = management.status(config);
                List<String> counts = new ArrayList<String>();
                for (Map.Entry<String, Long> entry : new TreeMap<String, Long>(status.getTableCounts()).entrySet()) {
                    counts.add(entry.getKey() + "=" + entry.getValue());
                }
                Integer schemaVersion = status.getSchemaVersion();
                return new StorageSummary(status.getProduct(), status.getDialect().label(),
                        status.isSchemaPresent(), status.isEmpty(),
                        schemaVersion == null ? "-" : String.valueOf(schemaVersion),
                        counts, status.getMissingTables());
            }
        });
    }

    /**
     * One page of reward items an operator has to look at: unclaimed, failed, in flight and
     * ambiguous ones. Terminal successes are excluded, and nothing here changes a state.
     */
    @Override
    public CompletableFuture<ReconciliationPage> reconciliation(final int page, final int pageSize) {
        final GuildActivityRepository repository = activityRepository;
        if (repository == null) {
            return GuildAdminGateway.unavailable("活动对账后端未接入");
        }
        final int size = pageSize <= 0 ? RECONCILIATION_PAGE_SIZE
                : Math.min(pageSize, RECONCILIATION_MAX_PAGE_SIZE);
        final int index = Math.max(0, page);
        return operations.storageTask(new Callable<ReconciliationPage>() {
            @Override public ReconciliationPage call() {
                List<ActivityRewardItem> items = new ArrayList<ActivityRewardItem>();
                for (ActivityRewardState state : RECONCILIATION_STATES) {
                    items.addAll(repository.listRewardItemsByState(state, RECONCILIATION_SCAN_PER_STATE));
                }
                Collections.sort(items, new Comparator<ActivityRewardItem>() {
                    @Override public int compare(ActivityRewardItem left, ActivityRewardItem right) {
                        if (left.getUpdatedAt() != right.getUpdatedAt()) {
                            return left.getUpdatedAt() > right.getUpdatedAt() ? -1 : 1;
                        }
                        return left.getItemId() > right.getItemId() ? -1 : left.getItemId() < right.getItemId() ? 1 : 0;
                    }
                });
                int total = items.size();
                int from = Math.min(index * size, total);
                int to = Math.min(from + size, total);
                List<ReconciliationEntry> entries = new ArrayList<ReconciliationEntry>(to - from);
                for (ActivityRewardItem item : items.subList(from, to)) {
                    entries.add(new ReconciliationEntry(
                            item.getPlayerId() == null ? "" : item.getPlayerId().toString(),
                            item.getGuildId(),
                            item.getActivityDateText(),
                            item.getTierIndex(),
                            item.getType() == null ? "-" : item.getType().name(),
                            item.getAmount() == null ? 0L : item.getAmount().longValue(),
                            item.getState() == null ? "-" : item.getState().name(),
                            item.getAttempts(),
                            item.getDetail()));
                }
                return new ReconciliationPage(entries, total, index, size);
            }
        });
    }

    // ------------------------------------------------------------------ gateway: writes

    @Override
    public CompletableFuture<Mutation> setLevelAndExperience(Patch patch) {
        requirePatch(patch);
        return setLevelAndExperience(patch.getGuildId(), patch.getLevel(), patch.getExperience(),
                patch.getExpectedUpdatedAt(), patch.getActorId(), patch.getActorName(), patch.getReason())
                .thenApply(new Function<GuildView, Mutation>() {
                    @Override public Mutation apply(GuildView view) {
                        return new Mutation(view.getId(), view.getLevel(), view.getExperience(), null, null, 0);
                    }
                });
    }

    /**
     * Deletes a guild. The panel performs the typed guild-ID confirmation before calling this, so
     * the {@link Patch} carries no confirmation text; use
     * {@link #deleteGuild(long, long, UUID, String, String, String)} from the console path, which
     * verifies the confirmation string here.
     */
    @Override
    public CompletableFuture<Mutation> deleteGuild(final Patch patch) {
        requirePatch(patch);
        final long guildId = patch.getGuildId();
        return deleteGuild(guildId, patch.getExpectedUpdatedAt(), patch.getActorId(), patch.getActorName(),
                patch.getReason(), String.valueOf(guildId))
                .thenApply(new Function<GuildDeletionSnapshot, Mutation>() {
                    @Override public Mutation apply(GuildDeletionSnapshot snapshot) {
                        return new Mutation(guildId, 0, 0L, snapshot.getSnapshotKey(), snapshot.getPayloadSha256(),
                                snapshot.getPendingRewards());
                    }
                });
    }

    // ------------------------------------------------------------------ level and experience

    public CompletableFuture<GuildView> setLevel(long guildId, int level, long expectedUpdatedAt, UUID actorId,
                                                 String actorName, String reason) {
        validateLevel(level);
        final Guild before = current(guildId);
        final AdminAuditEntry audit = guildAudit(AdminAction.SET_LEVEL, guildId, before, actorId, actorName, reason,
                "level", Integer.valueOf(before.getLevel()), Integer.valueOf(level));
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setLevel(guildId, level, expectedUpdatedAt, audit);
            }
        });
    }

    public CompletableFuture<GuildView> setExperience(long guildId, long experience, long expectedUpdatedAt,
                                                      UUID actorId, String actorName, String reason) {
        validateExperience(experience);
        final Guild before = current(guildId);
        final AdminAuditEntry audit = guildAudit(AdminAction.SET_EXPERIENCE, guildId, before, actorId, actorName, reason,
                "experience", Long.valueOf(before.getExperience()), Long.valueOf(experience));
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setExperience(guildId, experience, expectedUpdatedAt, audit);
            }
        });
    }

    /** Adds experience; {@code amount} must be positive. */
    public CompletableFuture<GuildView> addExperience(long guildId, long amount, long expectedUpdatedAt,
                                                      UUID actorId, String actorName, String reason) {
        validateAmount(amount);
        final Guild before = current(guildId);
        final AdminAuditEntry audit = guildAudit(AdminAction.ADJUST_EXPERIENCE, guildId, before, actorId, actorName,
                reason, "experience", Long.valueOf(before.getExperience()), "+" + amount);
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.adjustExperience(guildId, amount, expectedUpdatedAt, audit);
            }
        });
    }

    /** Subtracts experience; {@code amount} must be positive and must not take the guild below zero. */
    public CompletableFuture<GuildView> removeExperience(long guildId, long amount, long expectedUpdatedAt,
                                                        UUID actorId, String actorName, String reason) {
        validateAmount(amount);
        final Guild before = current(guildId);
        final AdminAuditEntry audit = guildAudit(AdminAction.ADJUST_EXPERIENCE, guildId, before, actorId, actorName,
                reason, "experience", Long.valueOf(before.getExperience()), "-" + amount);
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.adjustExperience(guildId, -amount, expectedUpdatedAt, audit);
            }
        });
    }

    public CompletableFuture<GuildView> setLevelAndExperience(long guildId, int level, long experience,
                                                              long expectedUpdatedAt, UUID actorId, String actorName,
                                                              String reason) {
        validateLevel(level);
        validateExperience(experience);
        final Guild before = current(guildId);
        final AdminAuditEntry audit = guildAudit(AdminAction.SET_LEVEL, guildId, before, actorId, actorName, reason,
                "level/experience", before.getLevel() + "/" + before.getExperience(), level + "/" + experience);
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setLevelAndExperience(guildId, level, experience, expectedUpdatedAt, audit);
            }
        });
    }

    // ------------------------------------------------------------------ profile

    public CompletableFuture<GuildView> rename(long guildId, String name, long expectedUpdatedAt, UUID actorId,
                                               String actorName, String reason) {
        final GuildName validated = new GuildName(name);
        validationPolicy.validateGuildName(validated);
        final Guild before = current(guildId);
        final AdminAuditEntry audit = guildAudit(AdminAction.SET_NAME, guildId, before, actorId, actorName, reason,
                "name", before.getName().getDisplay(), validated.getDisplay());
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setName(guildId, validated, expectedUpdatedAt, audit);
            }
        });
    }

    public CompletableFuture<GuildView> setTag(long guildId, String tag, long expectedUpdatedAt, UUID actorId,
                                               String actorName, String reason) {
        final String validated = validateText(tag, "标签");
        validationPolicy.validateTag(validated);
        final Guild before = current(guildId);
        final AdminAuditEntry audit = guildAudit(AdminAction.SET_TAG, guildId, before, actorId, actorName, reason,
                "tag", before.getTag(), validated);
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setProfile(guildId, validated, null, null, null, expectedUpdatedAt, audit);
            }
        });
    }

    /** Sets or clears (empty string) the independent tag color. */
    public CompletableFuture<GuildView> setTagColor(long guildId, String color, long expectedUpdatedAt, UUID actorId,
                                                    String actorName, String reason) {
        final String validated = validateText(color, "标签颜色");
        final Guild before = current(guildId);
        final AdminAuditEntry audit = guildAudit(AdminAction.SET_TAG_COLOR, guildId, before, actorId, actorName, reason,
                "tag_color", before.getTagColor(), validated);
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setProfile(guildId, null, validated, null, null, expectedUpdatedAt, audit);
            }
        });
    }

    public CompletableFuture<GuildView> setMotd(long guildId, String motd, long expectedUpdatedAt, UUID actorId,
                                                String actorName, String reason) {
        final String validated = validateMotd(motd);
        final Guild before = current(guildId);
        final AdminAuditEntry audit = guildAudit(AdminAction.SET_MOTD, guildId, before, actorId, actorName, reason,
                "motd", before.getMotd(), validated);
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setProfile(guildId, null, null, validated, null, expectedUpdatedAt, audit);
            }
        });
    }

    public CompletableFuture<GuildView> setPublic(long guildId, boolean value, long expectedUpdatedAt, UUID actorId,
                                                  String actorName, String reason) {
        final Guild before = current(guildId);
        final AdminAuditEntry audit = guildAudit(AdminAction.SET_PUBLIC, guildId, before, actorId, actorName, reason,
                "public_guild", Boolean.valueOf(before.isPublicGuild()), Boolean.valueOf(value));
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setProfile(guildId, null, null, null, Boolean.valueOf(value), expectedUpdatedAt, audit);
            }
        });
    }

    // ------------------------------------------------------------------ members

    public CompletableFuture<GuildView> setMemberRole(long guildId, final UUID playerId, String playerName,
                                                      final GuildRole role, long expectedUpdatedAt, UUID actorId,
                                                      String actorName, String reason) {
        requirePlayer(playerId);
        if (role == null) {
            throw new GuildServiceException("请选择成员职位。");
        }
        final Guild before = current(guildId);
        GuildMember member = before.getMember(playerId);
        if (member == null) {
            throw new GuildServiceException("该玩家不在此公会。");
        }
        AdminAction action = role == GuildRole.OWNER ? AdminAction.TRANSFER_OWNERSHIP : AdminAction.SET_MEMBER_ROLE;
        final AdminAuditEntry audit = memberAudit(action, guildId, before, playerId, playerName, actorId, actorName,
                reason, "role", member.getRole().name(), role.name());
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setMemberRole(guildId, playerId, role, expectedUpdatedAt, audit);
            }
        });
    }

    public CompletableFuture<GuildView> kickMember(long guildId, final UUID playerId, String playerName,
                                                   long expectedUpdatedAt, UUID actorId, String actorName,
                                                   String reason) {
        requirePlayer(playerId);
        final Guild before = current(guildId);
        GuildMember member = before.getMember(playerId);
        if (member == null) {
            throw new GuildServiceException("该玩家不在此公会。");
        }
        if (before.getOwnerId().equals(playerId)) {
            throw new GuildServiceException("不能移除会长，请先转让会长。");
        }
        final AdminAuditEntry audit = memberAudit(AdminAction.REMOVE_MEMBER, guildId, before, playerId, playerName,
                actorId, actorName, reason, "role", member.getRole().name(), "removed");
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.removeMember(guildId, playerId, expectedUpdatedAt, audit);
            }
        });
    }

    public CompletableFuture<GuildView> transferOwnership(long guildId, final UUID playerId, String playerName,
                                                          long expectedUpdatedAt, UUID actorId, String actorName,
                                                          String reason) {
        requirePlayer(playerId);
        final Guild before = current(guildId);
        if (before.getMember(playerId) == null) {
            throw new GuildServiceException("该玩家不在此公会。");
        }
        if (before.getOwnerId().equals(playerId)) {
            throw new GuildServiceException("该玩家已经是会长。");
        }
        final AdminAuditEntry audit = memberAudit(AdminAction.TRANSFER_OWNERSHIP, guildId, before, playerId, playerName,
                actorId, actorName, reason, "owner", before.getOwnerId().toString(), playerId.toString());
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.transferOwnership(guildId, playerId, expectedUpdatedAt, audit);
            }
        });
    }

    public CompletableFuture<GuildView> setMemberTitle(long guildId, final UUID playerId, String playerName,
                                                       String text, String formatting, long expectedUpdatedAt,
                                                       UUID actorId, String actorName, String reason) {
        requirePlayer(playerId);
        final MemberTitle title = MemberTitle.of(text, formatting);
        validationPolicy.validateTitle(title);
        final Guild before = current(guildId);
        GuildMember member = before.getMember(playerId);
        if (member == null) {
            throw new GuildServiceException("该玩家不在此公会。");
        }
        final AdminAuditEntry audit = memberAudit(AdminAction.SET_MEMBER_TITLE, guildId, before, playerId, playerName,
                actorId, actorName, reason, "title",
                member.getCustomTitle().getFormatting() + String.valueOf(member.getCustomTitle().getCustomText()),
                title.getFormatting() + String.valueOf(title.getCustomText()));
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setMemberTitle(guildId, playerId, title, expectedUpdatedAt, audit);
            }
        });
    }

    public CompletableFuture<GuildView> setMemberNickname(long guildId, final UUID playerId, String playerName,
                                                          String nickname, long expectedUpdatedAt, UUID actorId,
                                                          String actorName, String reason) {
        requirePlayer(playerId);
        final String validated = validateNickname(nickname);
        final Guild before = current(guildId);
        GuildMember member = before.getMember(playerId);
        if (member == null) {
            throw new GuildServiceException("该玩家不在此公会。");
        }
        final AdminAuditEntry audit = memberAudit(AdminAction.SET_MEMBER_NICKNAME, guildId, before, playerId, playerName,
                actorId, actorName, reason, "nickname", member.getNickname(), validated);
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setMemberNickname(guildId, playerId, validated, expectedUpdatedAt, audit);
            }
        });
    }

    /** Sets the mute deadline; {@code 0} lifts the mute. */
    public CompletableFuture<GuildView> setMemberMuted(long guildId, final UUID playerId, String playerName,
                                                       long mutedUntilEpochMillis, long expectedUpdatedAt, UUID actorId,
                                                       String actorName, String reason) {
        requirePlayer(playerId);
        if (mutedUntilEpochMillis < 0L) {
            throw new GuildServiceException("禁言截止时间不能为负数。");
        }
        final Guild before = current(guildId);
        GuildMember member = before.getMember(playerId);
        if (member == null) {
            throw new GuildServiceException("该玩家不在此公会。");
        }
        final AdminAuditEntry audit = memberAudit(AdminAction.SET_MEMBER_MUTE, guildId, before, playerId, playerName,
                actorId, actorName, reason, "muted_until",
                Long.valueOf(member.getMutedUntilEpochMillis()), Long.valueOf(mutedUntilEpochMillis));
        return mutate(guildId, audit, new Callable<Guild>() {
            @Override public Guild call() {
                return store.setMemberMutedUntil(guildId, playerId, mutedUntilEpochMillis, expectedUpdatedAt, audit);
            }
        });
    }

    // ------------------------------------------------------------------ delete

    /**
     * Deletes a guild after auditing it and storing its deletion snapshot in the same transaction.
     *
     * @param confirmation the guild ID typed by the administrator; it must match {@code guildId}.
     */
    public CompletableFuture<GuildDeletionSnapshot> deleteGuild(long guildId, long expectedUpdatedAt,
                                                                UUID actorId, String actorName, String reason,
                                                                String confirmation) {
        if (confirmation == null || !confirmation.trim().equals(String.valueOf(guildId))) {
            throw new GuildServiceException("删除公会需要输入公会 ID 作为二次确认。");
        }
        final Guild before = current(guildId);
        final AdminAuditEntry audit = AdminAuditEntry.builder(AdminAction.DELETE_GUILD, guildId)
                .actor(actorId, actorName)
                .guildName(before.getName().getDisplay())
                .field("guild", before.getName().getDisplay() + "#" + guildId, "deleted")
                .reason(boundReason(reason))
                .build();
        CompletableFuture<GuildDeletionSnapshot> deleted = operations.managedStorageChange(guildId,
                new Callable<GuildDeletionSnapshot>() {
                    @Override public GuildDeletionSnapshot call() throws Exception {
                        try {
                            return store.deleteGuild(guildId, expectedUpdatedAt, audit, actorId, actorName,
                                    boundReason(reason), deleteContributor);
                        } catch (AdminPreconditionException failure) {
                            throw new GuildServiceException(failure.getMessage(), failure);
                        } catch (IllegalArgumentException failure) {
                            throw new GuildServiceException(failure.getMessage(), failure);
                        }
                    }
                }, true, new Function<GuildDeletionSnapshot, Guild>() {
                    @Override public Guild apply(GuildDeletionSnapshot ignored) { return null; }
                });
        deleted.whenComplete((snapshot, failure) -> recordRefused(audit, failure));
        return deleted;
    }

    // ------------------------------------------------------------------ audit reads

    public CompletableFuture<List<AdminAuditEntry>> recentAudit(final int limit) {
        return operations.storageTask(new Callable<List<AdminAuditEntry>>() {
            @Override public List<AdminAuditEntry> call() {
                return store.recentAudit(limit);
            }
        });
    }

    public CompletableFuture<List<GuildDeletionSnapshot>> recentDeletions(final int limit) {
        return operations.storageTask(new Callable<List<GuildDeletionSnapshot>>() {
            @Override public List<GuildDeletionSnapshot> call() {
                return store.recentDeletions(limit);
            }
        });
    }

    // ------------------------------------------------------------------ internals

    private Guild current(long guildId) {
        return service.snapshotGuild(guildId);
    }

    /** Queues one audited store write on the serial storage writer and publishes its result. */
    private CompletableFuture<GuildView> mutate(long guildId, final AdminAuditEntry audit,
                                                final Callable<Guild> work) {
        CompletableFuture<Guild> changed = operations.managedStorageChange(guildId, new Callable<Guild>() {
            @Override public Guild call() throws Exception {
                try {
                    return work.call();
                } catch (AdminPreconditionException failure) {
                    throw new GuildServiceException(failure.getMessage(), failure);
                } catch (IllegalArgumentException failure) {
                    throw new GuildServiceException(failure.getMessage(), failure);
                }
            }
        }, false);
        CompletableFuture<GuildView> result = changed.thenApply(new Function<Guild, GuildView>() {
            @Override public GuildView apply(Guild stored) {
                return GuildView.from(stored);
            }
        });
        result.whenComplete((view, failure) -> recordRefused(audit, failure));
        return result;
    }

    /**
     * Records a refused or failed attempt. The audit of a refusal must never replace the failure the
     * caller is about to see, so every problem here is logged and swallowed.
     */
    private void recordRefused(AdminAuditEntry audit, Throwable failure) {
        if (failure == null) {
            return;
        }
        try {
            if (!operations.isRunningOnPrimaryThread()) {
                return;
            }
            final AdminAuditEntry refused = audit.withResult(AuditResult.FAILED, describe(failure));
            operations.storageTask(new Callable<Void>() {
                @Override public Void call() {
                    store.recordAudit(refused);
                    return null;
                }
            }).whenComplete((ignored, auditFailure) -> {
                if (auditFailure != null) {
                    logger.log(Level.WARNING, "无法写入被拒绝的管理操作审计记录。", unwrap(auditFailure));
                }
            });
        } catch (RuntimeException exception) {
            logger.log(Level.WARNING, "无法排队被拒绝的管理操作审计记录。", exception);
        }
    }

    private static String describe(Throwable failure) {
        Throwable cause = unwrap(failure);
        String message = cause.getMessage();
        String text = cause.getClass().getSimpleName() + (message == null ? "" : ": " + message);
        return text.length() <= 900 ? text : text.substring(0, 900);
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static AdminAuditEntry guildAudit(AdminAction action, long guildId, Guild before, UUID actorId,
                                              String actorName, String reason, String fieldKey, Object oldValue,
                                              Object newValue) {
        return AdminAuditEntry.builder(action, guildId)
                .actor(actorId, actorName)
                .guildName(before.getName().getDisplay())
                .field(fieldKey, oldValue, newValue)
                .reason(boundReason(reason))
                .build();
    }

    private static AdminAuditEntry memberAudit(AdminAction action, long guildId, Guild before, UUID playerId,
                                               String playerName, UUID actorId, String actorName, String reason,
                                               String fieldKey, Object oldValue, Object newValue) {
        return AdminAuditEntry.builder(action, guildId)
                .actor(actorId, actorName)
                .guildName(before.getName().getDisplay())
                .target(playerId, playerName)
                .field(fieldKey, oldValue, newValue)
                .reason(boundReason(reason))
                .build();
    }

    private static String boundReason(String reason) {
        if (reason == null) {
            return "";
        }
        String trimmed = reason.trim();
        return trimmed.length() <= MAX_REASON_CHARS ? trimmed : trimmed.substring(0, MAX_REASON_CHARS);
    }

    private void validateLevel(int level) {
        if (level < Guild.MIN_LEVEL) {
            throw new GuildServiceException("等级不能低于 " + Guild.MIN_LEVEL + "。");
        }
        if (level > maxLevel) {
            throw new GuildServiceException("等级不能超过服务器上限 " + maxLevel + "。");
        }
    }

    private static void validateExperience(long experience) {
        if (experience < 0L) {
            throw new GuildServiceException("经验不能为负数。");
        }
    }

    private static void validateAmount(long amount) {
        if (amount <= 0L) {
            throw new GuildServiceException("经验调整量必须大于 0。");
        }
    }

    private static void requirePlayer(UUID playerId) {
        if (playerId == null) {
            throw new GuildServiceException("请选择成员。");
        }
    }

    private static void requirePatch(Patch patch) {
        if (patch == null) {
            throw new GuildServiceException("缺少管理操作参数。");
        }
    }

    /** Normalizes stored guild text and rejects values the aggregate could not reload. */
    private static String validateText(String value, String label) {
        String raw = value == null ? "" : value;
        try {
            return LegacyColorCodec.normalize(Normalizer.normalize(raw, Normalizer.Form.NFKC));
        } catch (IllegalArgumentException invalid) {
            throw new GuildServiceException(label + "包含无效的颜色代码：" + invalid.getMessage(), invalid);
        }
    }

    private static String validateMotd(String motd) {
        String normalized = validateText(motd, "公告");
        int visible = LegacyColorCodec.visibleLength(normalized);
        if (visible > Guild.MAX_MOTD_VISIBLE_LENGTH) {
            throw new GuildServiceException("公告长度不能超过 " + Guild.MAX_MOTD_VISIBLE_LENGTH + " 个可见字符。");
        }
        return normalized;
    }

    private static String validateNickname(String nickname) {
        if (nickname == null) {
            return "";
        }
        String normalized = Normalizer.normalize(nickname, Normalizer.Form.NFKC).trim();
        if (normalized.codePointCount(0, normalized.length()) > MAX_NICKNAME_CODE_POINTS) {
            throw new GuildServiceException("昵称长度不能超过 " + MAX_NICKNAME_CODE_POINTS + " 个字符。");
        }
        return normalized;
    }
}

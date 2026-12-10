package com.guild.bukkit.service;

import com.guild.bukkit.placeholder.GuildDisplaySnapshots;
import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildMember;
import com.guild.core.GuildName;
import com.guild.core.GuildPermissionKey;
import com.guild.core.GuildRole;
import com.guild.core.MemberTitle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Main-thread service facade around core aggregates. Persistence is intentionally behind
 * {@link GuildRepository}, so this class remains usable while a JDBC adapter evolves.
 */
public final class BukkitGuildService implements AutoCloseable {
    /** Receives committed cache changes on the primary thread; implementations must not throw. */
    public interface Observer {
        void onGuildCommitted(Guild guild);
        void onGuildDeleted(long guildId);
    }

    private final GuildRepository repository;
    private final BooleanSupplier primaryThread;
    private final GuildCapacity capacity;
    private final GuildValidationPolicy validationPolicy;
    private final GuildDisplaySnapshots displaySnapshots;
    private final Map<GuildId, Guild> guilds = new HashMap<GuildId, Guild>();
    private final Map<String, GuildId> names = new HashMap<String, GuildId>();
    private final Map<UUID, GuildId> memberships = new HashMap<UUID, GuildId>();
    private final RequestRegistry pending = new RequestRegistry();
    private Observer observer;
    private Observer activityObserver;
    private boolean started;

    public BukkitGuildService(GuildRepository repository, BooleanSupplier primaryThread) {
        this(repository, primaryThread, new GuildCapacity(Integer.MAX_VALUE, 0), GuildValidationPolicy.coreLimits());
    }

    public BukkitGuildService(GuildRepository repository, BooleanSupplier primaryThread, GuildCapacity capacity) {
        this(repository, primaryThread, capacity, GuildValidationPolicy.coreLimits());
    }

    public BukkitGuildService(GuildRepository repository, BooleanSupplier primaryThread, GuildCapacity capacity,
                              GuildValidationPolicy validationPolicy) {
        this(repository, primaryThread, capacity, validationPolicy, null);
    }

    /**
     * @param displaySnapshots optional chat display cache published at every committed change; it
     *                         is refreshed only on the primary thread and never affects the result
     */
    public BukkitGuildService(GuildRepository repository, BooleanSupplier primaryThread, GuildCapacity capacity,
                              GuildValidationPolicy validationPolicy, GuildDisplaySnapshots displaySnapshots) {
        if (repository == null || primaryThread == null || capacity == null || validationPolicy == null) {
            throw new NullPointerException("repository, primaryThread, capacity and validationPolicy are required");
        }
        this.repository = repository;
        this.primaryThread = primaryThread;
        this.capacity = capacity;
        this.validationPolicy = validationPolicy;
        this.displaySnapshots = displaySnapshots;
    }

    /**
     * Installs the committed-cache observer. Call it before {@link #startWithLoaded(List)} so the
     * startup preload is observed too. Observer failures never change a committed result.
     */
    public void setObserver(Observer observer) {
        requirePrimaryThread();
        this.observer = observer;
    }

    public void setActivityObserver(Observer observer) {
        requirePrimaryThread();
        this.activityObserver = observer;
    }

    public RequestRegistry.PendingEntry pendingInvitation(UUID playerId) {
        requireReady();
        return pending.invitation(playerId, System.currentTimeMillis());
    }

    public RequestRegistry.PendingEntry pendingRequest(UUID playerId) {
        requireReady();
        return pending.request(playerId, System.currentTimeMillis());
    }

    public GuildRole getPermissionMinimumRole(long guildId, GuildPermissionKey key) {
        return requireGuild(guildId).getPermissionMinimumRole(key);
    }

    /**
     * Publishes an already loaded storage snapshot into the primary-thread cache.
     * Repository open/migration/load must happen off-thread before this method.
     */
    public void startWithLoaded(List<Guild> loadedGuilds) {
        requirePrimaryThread();
        if (loadedGuilds == null) {
            throw new NullPointerException("loadedGuilds");
        }
        if (started) {
            return;
        }
        for (Guild stored : loadedGuilds) {
            if (stored == null) {
                throw new GuildServiceException("持久化数据中存在空公会记录。");
            }
            addLoaded(stored.copy());
        }
        started = true;
        for (Guild stored : loadedGuilds) {
            notifyCommitted(stored);
        }
    }

    /**
     * JDBC startup on the Bukkit thread is unsafe. Use AsyncGuildOperations.openAndLoad
     * followed by {@link #startWithLoaded(List)} instead.
     */
    @Deprecated
    public void start() {
        throw new IllegalStateException("Use AsyncGuildOperations.openAndLoad followed by startWithLoaded");
    }

    public Optional<GuildView> findById(long guildId) {
        requireReady();
        Guild guild = guilds.get(new GuildId(guildId));
        return guild == null ? Optional.<GuildView>empty() : Optional.of(GuildView.from(guild));
    }

    public long getGuildRevision(long guildId) {
        return requireGuild(guildId).getUpdatedAt();
    }

    public Optional<GuildView> findByName(String name) {
        requireReady();
        GuildName guildName = new GuildName(name);
        GuildId id = names.get(guildName.getNormalized());
        return id == null ? Optional.<GuildView>empty() : findById(id.value());
    }

    public Optional<GuildView> findByMember(UUID playerId) {
        requireReady();
        GuildId id = memberships.get(requirePlayerId(playerId));
        return id == null ? Optional.<GuildView>empty() : findById(id.value());
    }

    public List<GuildView> listGuilds() {
        requireReady();
        List<GuildView> result = new ArrayList<GuildView>(guilds.size());
        for (Guild guild : guilds.values()) {
            result.add(GuildView.from(guild));
        }
        Collections.sort(result, new java.util.Comparator<GuildView>() {
            @Override
            public int compare(GuildView first, GuildView second) {
                return first.getNormalizedName().compareTo(second.getNormalizedName());
            }
        });
        return Collections.unmodifiableList(result);
    }

    public GuildView create(UUID ownerId, String name) {
        requireReady();
        ownerId = requirePlayerId(ownerId);
        if (memberships.containsKey(ownerId)) {
            throw new GuildServiceException("你已经加入了一个公会。");
        }
        GuildName guildName = validName(name);
        if (names.containsKey(guildName.getNormalized())) {
            throw new GuildServiceException("该公会名称已经存在。");
        }
        if (!capacity.canAddMember(Guild.MIN_LEVEL, 0)) {
            throw new GuildServiceException("当前成员容量配置不允许创建公会。");
        }
        Guild unsaved = new Guild(new GuildId(0L), guildName, ownerId);
        Guild guild;
        try {
            guild = repository.create(unsaved);
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
        if (guild.getId().value() <= 0L) {
            throw new GuildServiceException("公会存储没有返回有效的公会 ID。");
        }
        addLoaded(guild.copy());
        notifyCommitted(guild);
        return GuildView.from(guild);
    }

    public void rename(long guildId, String name) {
        Guild guild = requireGuild(guildId);
        GuildName guildName = validName(name);
        GuildId existing = names.get(guildName.getNormalized());
        if (existing != null && !existing.equals(guild.getId())) {
            throw new GuildServiceException("该公会名称已经存在。");
        }
        try {
            // The JDBC repository reserves the normalized name atomically before cache mutation.
            repository.rename(guild.getId(), guildName);
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
        names.remove(guild.getName().getNormalized());
        guild.rename(guildName);
        names.put(guildName.getNormalized(), guild.getId());
    }

    public void setTag(long guildId, String tag) {
        Guild guild = requireGuild(guildId);
        try {
            validationPolicy.validateTag(tag);
            guild.setTag(tag);
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
        save(guild);
    }

    public void setTagColor(long guildId, String color) {
        Guild guild = requireGuild(guildId);
        try {
            guild.setTagColor(color);
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
        save(guild);
    }

    public void setMotd(long guildId, String motd) {
        Guild guild = requireGuild(guildId);
        try {
            guild.setMotd(motd);
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
        save(guild);
    }

    public void setPublic(long guildId, boolean value) {
        Guild guild = requireGuild(guildId);
        guild.setPublicGuild(value);
        save(guild);
    }

    public void invite(long guildId, UUID playerId) {
        requireReady();
        playerId = requirePlayerId(playerId);
        if (memberships.containsKey(playerId)) {
            throw new GuildServiceException("该玩家已经加入公会。");
        }
        Guild guild = requireGuild(guildId);
        assertHasMemberCapacity(guild);
        pending.invite(playerId, guildId, System.currentTimeMillis());
    }

    /** Creates an in-memory request for a non-public guild; it intentionally stores no guild name. */
    public void requestJoin(UUID playerId, long guildId) {
        requireReady();
        playerId = requirePlayerId(playerId);
        if (memberships.containsKey(playerId)) {
            throw new GuildServiceException("你已经加入了一个公会。");
        }
        Guild guild = requireGuild(guildId);
        if (guild.isPublicGuild()) {
            throw new GuildServiceException("该公会是公开公会，请直接使用 /guild join 加入。");
        }
        pending.requestJoin(playerId, guildId, System.currentTimeMillis());
    }

    public List<RequestRegistry.PendingEntry> joinRequests(long guildId) {
        requireReady();
        requireGuild(guildId);
        return pending.requestsForGuild(guildId, System.currentTimeMillis());
    }

    public void cancelJoinRequest(UUID playerId) {
        requireReady();
        if (!pending.cancelRequest(requirePlayerId(playerId), System.currentTimeMillis())) {
            throw new GuildServiceException("你没有待取消的入会申请。");
        }
    }

    public void rejectJoinRequest(long guildId, UUID playerId) {
        requireReady();
        requestedEntry(guildId, playerId);
        if (!pending.cancelRequest(requirePlayerId(playerId), System.currentTimeMillis())) {
            throw new GuildServiceException("找不到该玩家的入会申请或申请已过期。");
        }
    }

    public GuildView acceptInvite(UUID playerId) {
        RequestRegistry.PendingEntry invitation = invitedEntry(playerId);
        return join(playerId, invitation.getGuildId(), false);
    }

    public void declineInvite(UUID playerId) {
        requireReady();
        if (!pending.declineInvitation(requirePlayerId(playerId), System.currentTimeMillis())) {
            throw new GuildServiceException("你没有待处理的公会邀请或邀请已过期。");
        }
    }

    public GuildView join(UUID playerId, long guildId, boolean publicOnly) {
        requireReady();
        playerId = requirePlayerId(playerId);
        if (memberships.containsKey(playerId)) {
            throw new GuildServiceException("你已经加入了一个公会。");
        }
        Guild guild = requireGuild(guildId);
        if (publicOnly && !guild.isPublicGuild()) {
            throw new GuildServiceException("该公会不是公开公会，需要邀请才能加入。");
        }
        assertHasMemberCapacity(guild);
        try {
            guild.addMember(playerId);
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
        memberships.put(playerId, guild.getId());
        clearPendingForJoinedPlayer(playerId);
        save(guild);
        return GuildView.from(guild);
    }

    public void leave(UUID playerId) {
        requireReady();
        Guild guild = requireMemberGuild(playerId);
        if (guild.getOwnerId().equals(playerId)) {
            throw new GuildServiceException("会长不能直接退出，请先转让会长或解散公会。");
        }
        guild.removeMember(playerId);
        memberships.remove(playerId);
        save(guild);
    }

    public void kick(long guildId, UUID playerId) {
        Guild guild = requireGuild(guildId);
        if (guild.getOwnerId().equals(playerId)) {
            throw new GuildServiceException("不能踢出会长。");
        }
        try {
            guild.removeMember(playerId);
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException("该玩家不在此公会。", exception);
        }
        memberships.remove(playerId);
        clearPendingForJoinedPlayer(playerId);
        save(guild);
    }

    public void changeRole(long guildId, UUID playerId, GuildRole role) {
        Guild guild = requireGuild(guildId);
        try {
            guild.changeMemberRole(playerId, role);
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
        save(guild);
    }

    public void transferOwnership(long guildId, UUID playerId) {
        Guild guild = requireGuild(guildId);
        try {
            guild.transferOwnership(playerId);
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
        save(guild);
    }

    public void disband(long guildId) {
        Guild guild = requireGuild(guildId);
        try {
            repository.delete(guild.getId());
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
        guilds.remove(guild.getId());
        names.remove(guild.getName().getNormalized());
        for (UUID memberId : guild.getMembers().keySet()) {
            memberships.remove(memberId);
        }
        pending.clearGuild(guild.getId().value());
        notifyDeleted(guild.getId().value());
    }

    public void setTitle(long guildId, UUID playerId, MemberTitle title) {
        Guild guild = requireGuild(guildId);
        try {
            validationPolicy.validateTitle(title);
            guild.setMemberTitle(playerId, title);
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
        save(guild);
    }

    public void clearTitle(long guildId, UUID playerId) {
        setTitle(guildId, playerId, MemberTitle.clear());
    }

    /** Replaces title text while retaining the separately configured formatting prefix. */
    public void setTitleText(long guildId, UUID playerId, String text) {
        Guild guild = requireGuild(guildId);
        GuildMember member = guild.getMember(playerId);
        if (member == null) {
            throw new GuildServiceException("该玩家不在此公会。");
        }
        try {
            MemberTitle title = MemberTitle.of(text, member.getCustomTitle().getFormatting());
            validationPolicy.validateTitle(title);
            guild.setMemberTitle(playerId, title);
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
        save(guild);
    }

    /** Replaces the formatting prefix while retaining separately configured title text. */
    public void setTitleFormatting(long guildId, UUID playerId, String formatting) {
        Guild guild = requireGuild(guildId);
        GuildMember member = guild.getMember(playerId);
        if (member == null) {
            throw new GuildServiceException("该玩家不在此公会。");
        }
        MemberTitle previous = member.getCustomTitle();
        try {
            guild.setMemberTitle(playerId, MemberTitle.of(previous.getCustomText(), formatting));
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
        save(guild);
    }

    public void setMuted(long guildId, UUID playerId, boolean muted) {
        Guild guild = requireGuild(guildId);
        try {
            guild.setMemberMuted(playerId, muted);
        } catch (IllegalArgumentException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
        save(guild);
    }

    public void setPermissionMinimumRole(long guildId, GuildPermissionKey key, GuildRole role) {
        Guild guild = requireGuild(guildId);
        guild.setPermissionMinimumRole(key, role);
        save(guild);
    }

    public boolean hasGuildPermission(UUID playerId, long guildId, GuildPermissionKey key) {
        Guild guild = requireGuild(guildId);
        return guild.hasPermission(playerId, key);
    }

    public GuildRole getMemberRole(long guildId, UUID playerId) {
        GuildMember member = requireGuild(guildId).getMember(playerId);
        if (member == null) {
            throw new GuildServiceException("该玩家不在此公会。");
        }
        return member.getRole();
    }

    public boolean isMember(long guildId, UUID playerId) {
        GuildMember member = requireGuild(guildId).getMember(playerId);
        return member != null;
    }

    /**
     * Compatibility path for non-command callers. JDBC-backed repositories append
     * a ledger entry atomically; command paths use AsyncGuildOperations instead.
     */
    public void deposit(long guildId, long amount) {
        if (amount <= 0L) {
            throw new GuildServiceException("金额必须大于 0。");
        }
        Guild guild = requireGuild(guildId);
        try {
            long stored = repository.applyBankChange(guild.getId(), amount, null, "service_deposit");
            guild.setBankBalance(stored);
        } catch (GuildServiceException exception) {
            throw exception;
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
    }

    public boolean withdraw(long guildId, long amount) {
        if (amount <= 0L) {
            throw new GuildServiceException("金额必须大于 0。");
        }
        Guild guild = requireGuild(guildId);
        try {
            long stored = repository.applyBankChange(guild.getId(), -amount, null, "service_withdraw");
            guild.setBankBalance(stored);
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        } catch (GuildServiceException exception) {
            throw exception;
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
    }

    public void upgrade(long guildId) {
        Guild guild = requireGuild(guildId);
        guild.setLevel(guild.getLevel() + 1);
        save(guild);
    }

    public void flush() throws Exception {
        requireReady();
        repository.flush();
    }

    @Override
    public void close() throws Exception {
        if (started) {
            repository.flush();
        }
        repository.close();
        stop();
    }

    /** Releases the main-thread cache; the asynchronous writer owns repository shutdown. */
    public void stop() {
        requirePrimaryThread();
        started = false;
        guilds.clear();
        names.clear();
        memberships.clear();
        pending.clear();
        if (displaySnapshots != null) {
            displaySnapshots.clear();
        }
    }

    /*
     * The following package-private methods are deliberately the cache half of the
     * asynchronous write path. They are only called on the Bukkit primary thread;
     * AsyncGuildOperations performs repository I/O on its single writer thread and
     * calls publish methods only after the transaction has committed.
     */
    Guild prepareCreate(UUID ownerId, String name) {
        requireReady();
        ownerId = requirePlayerId(ownerId);
        if (memberships.containsKey(ownerId)) {
            throw new GuildServiceException("你已经加入了一个公会。");
        }
        GuildName guildName = validName(name);
        if (names.containsKey(guildName.getNormalized())) {
            throw new GuildServiceException("该公会名称已经存在。");
        }
        if (!capacity.canAddMember(Guild.MIN_LEVEL, 0)) {
            throw new GuildServiceException("当前成员容量配置不允许创建公会。");
        }
        return new Guild(new GuildId(0L), guildName, ownerId);
    }

    Guild snapshotGuild(long guildId) {
        return requireGuild(guildId).copy();
    }

    RequestRegistry.PendingEntry invitedEntry(UUID playerId) {
        requireReady();
        RequestRegistry.PendingEntry entry = pending.invitation(requirePlayerId(playerId), System.currentTimeMillis());
        if (entry == null) {
            throw new GuildServiceException("你没有待接受的公会邀请或邀请已过期。");
        }
        return entry;
    }

    RequestRegistry.PendingEntry requestedEntry(long guildId, UUID playerId) {
        requireReady();
        RequestRegistry.PendingEntry entry = pending.request(requirePlayerId(playerId), System.currentTimeMillis());
        if (entry == null || entry.getGuildId() != guildId) {
            throw new GuildServiceException("找不到该玩家的入会申请或申请已过期。");
        }
        return entry;
    }

    /** Runs on Bukkit's primary thread; only transient invitation/request maps are touched. */
    public int expirePendingRequests() {
        requireReady();
        return pending.expire(System.currentTimeMillis());
    }

    void assertPlayerHasNoGuild(UUID playerId) {
        requireReady();
        if (memberships.containsKey(requirePlayerId(playerId))) {
            throw new GuildServiceException("你已经加入了一个公会。");
        }
    }

    /** Main-thread capacity check used before invitation, join and invite acceptance snapshots are persisted. */
    void assertHasMemberCapacity(Guild guild) {
        requireReady();
        if (guild == null) {
            throw new NullPointerException("guild");
        }
        if (!capacity.canAddMember(guild.getLevel(), guild.getMembers().size())) {
            throw new GuildServiceException("该公会成员数量已达到上限（" + capacity.memberLimit(guild.getLevel()) + "）。");
        }
    }

    public int memberLimit(GuildView guild) {
        requireReady();
        if (guild == null) {
            throw new NullPointerException("guild");
        }
        return capacity.memberLimit(guild.getLevel());
    }

    void publishCreated(Guild stored) {
        requireReady();
        if (stored == null || stored.getId().value() <= 0L) {
            throw new GuildServiceException("公会存储没有返回有效的公会 ID。");
        }
        if (guilds.containsKey(stored.getId()) || names.containsKey(stored.getName().getNormalized())) {
            throw new GuildServiceException("公会缓存与已提交的数据不一致，请重试。");
        }
        for (UUID playerId : stored.getMembers().keySet()) {
            if (memberships.containsKey(playerId)) {
                throw new GuildServiceException("玩家公会状态已变化，请重试。");
            }
        }
        addLoaded(stored.copy());
        notifyCommitted(stored);
    }

    void publishReplacement(Guild replacement) {
        requireReady();
        if (replacement == null) {
            throw new NullPointerException("replacement");
        }
        Guild current = guilds.get(replacement.getId());
        if (current == null) {
            throw new GuildServiceException("找不到该公会。");
        }
        GuildId named = names.get(replacement.getName().getNormalized());
        if (named != null && !named.equals(replacement.getId())) {
            throw new GuildServiceException("该公会名称已经存在。");
        }
        for (UUID playerId : replacement.getMembers().keySet()) {
            GuildId membership = memberships.get(playerId);
            if (membership != null && !membership.equals(replacement.getId())) {
                throw new GuildServiceException("该玩家已经加入公会。");
            }
        }
        names.remove(current.getName().getNormalized());
        for (UUID playerId : current.getMembers().keySet()) {
            if (replacement.getId().equals(memberships.get(playerId))) {
                memberships.remove(playerId);
            }
        }
        Guild detached = replacement.copy();
        guilds.put(detached.getId(), detached);
        names.put(detached.getName().getNormalized(), detached.getId());
        for (UUID playerId : detached.getMembers().keySet()) {
            memberships.put(playerId, detached.getId());
        }
        notifyCommitted(detached);
    }

    void publishBankBalance(long guildId, long balance) {
        requireGuild(guildId).setBankBalance(balance);
    }

    void publishDeleted(long guildId) {
        requireReady();
        Guild guild = requireGuild(guildId);
        guilds.remove(guild.getId());
        names.remove(guild.getName().getNormalized());
        for (UUID memberId : guild.getMembers().keySet()) {
            memberships.remove(memberId);
        }
        pending.clearGuild(guild.getId().value());
        notifyDeleted(guild.getId().value());
    }

    void clearInvitation(UUID playerId) {
        requireReady();
        pending.clearInvitation(requirePlayerId(playerId));
    }

    void clearPendingForJoinedPlayer(UUID playerId) {
        requireReady();
        playerId = requirePlayerId(playerId);
        pending.clearInvitation(playerId);
        pending.clearRequestsForPlayer(playerId);
    }

    private Guild requireMemberGuild(UUID playerId) {
        GuildId guildId = memberships.get(requirePlayerId(playerId));
        if (guildId == null) {
            throw new GuildServiceException("你还没有加入公会。");
        }
        return guilds.get(guildId);
    }

    private Guild requireGuild(long guildId) {
        requireReady();
        Guild guild = guilds.get(new GuildId(guildId));
        if (guild == null) {
            throw new GuildServiceException("找不到该公会。");
        }
        return guild;
    }

    private GuildName validName(String rawName) {
        try {
            GuildName name = new GuildName(rawName);
            validationPolicy.validateGuildName(name);
            return name;
        } catch (RuntimeException exception) {
            throw new GuildServiceException(exception.getMessage(), exception);
        }
    }

    private void addLoaded(Guild guild) {
        GuildId id = guild.getId();
        if (guilds.put(id, guild) != null || names.put(guild.getName().getNormalized(), id) != null) {
            throw new GuildServiceException("持久化数据中存在重复公会 ID 或名称。");
        }
        for (UUID playerId : guild.getMembers().keySet()) {
            if (memberships.put(playerId, id) != null) {
                throw new GuildServiceException("持久化数据中有玩家加入多个公会。");
            }
        }
    }

    private void save(Guild guild) {
        try {
            repository.save(guild);
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
        notifyCommitted(guild);
    }

    private void notifyCommitted(Guild guild) {
        if (guild == null) {
            return;
        }
        GuildDisplaySnapshots snapshots = displaySnapshots;
        if (snapshots != null) {
            try {
                snapshots.publish(guild);
            } catch (RuntimeException ignored) {
                // A display cache failure must never invalidate the already committed guild state.
            }
        }
        notifyObserver(observer, current -> current.onGuildCommitted(guild));
        notifyObserver(activityObserver, current -> current.onGuildCommitted(guild));
    }

    private void notifyDeleted(long guildId) {
        GuildDisplaySnapshots snapshots = displaySnapshots;
        if (snapshots != null) {
            try {
                snapshots.remove(guildId);
            } catch (RuntimeException ignored) {
                // A display cache failure must never invalidate the already committed guild state.
            }
        }
        notifyObserver(observer, current -> current.onGuildDeleted(guildId));
        notifyObserver(activityObserver, current -> current.onGuildDeleted(guildId));
    }

    private void notifyObserver(Observer current, java.util.function.Consumer<Observer> action) {
        if (current == null) return;
        try {
            action.accept(current);
        } catch (RuntimeException failure) {
            java.util.logging.Logger.getLogger(BukkitGuildService.class.getName()).warning(
                    "公会缓存已提交，观察者更新失败: " + failure.getClass().getSimpleName());
        }
    }

    private GuildServiceException storageFailure(Exception exception) {
        return new GuildServiceException("公会数据保存失败，请联系管理员。", exception);
    }

    private void requireReady() {
        requirePrimaryThread();
        if (!started) {
            throw new IllegalStateException("Guild service has not started");
        }
    }

    private void requirePrimaryThread() {
        if (!primaryThread.getAsBoolean()) {
            throw new IllegalStateException("Guild service may only be used on the Bukkit primary thread");
        }
    }

    private static UUID requirePlayerId(UUID playerId) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        return playerId;
    }
}

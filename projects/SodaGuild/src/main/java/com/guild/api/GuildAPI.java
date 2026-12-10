package com.guild.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Integration API. Reads and async-write initiation must be called on Bukkit's
 * primary thread. Bukkit events follow cache publication on that thread. If the
 * primary thread is unavailable, pending futures can settle on another thread;
 * a committed upgrade can still return its persisted result.
 */
public interface GuildAPI {
    Optional<GuildData> getGuildById(long guildId);
    Optional<GuildData> getGuildByName(String name);
    Optional<GuildData> getGuildByMember(UUID playerId);
    List<GuildData> getGuilds();
    CompletableFuture<GuildData> createGuildAsync(UUID ownerId, String name);
    CompletableFuture<Void> disbandGuildAsync(long guildId, UUID actorId);
    CompletableFuture<GuildData> joinGuildAsync(UUID playerId, long guildId);
    CompletableFuture<Void> leaveGuildAsync(UUID playerId);
    CompletableFuture<Void> kickMemberAsync(long guildId, UUID playerId, UUID actorId);
    CompletableFuture<GuildData> upgradeGuildAsync(long guildId, UUID actorId);

    /** @deprecated Guild writes are asynchronous; use {@link #createGuildAsync(UUID, String)}. */
    @Deprecated
    default GuildData createGuild(UUID ownerId, String name) { throw asyncOnly(); }
    /** @deprecated Guild writes are asynchronous; use {@link #disbandGuildAsync(long, UUID)}. */
    @Deprecated
    default void disbandGuild(long guildId, UUID actorId) { throw asyncOnly(); }
    /** @deprecated Guild writes are asynchronous; use {@link #joinGuildAsync(UUID, long)}. */
    @Deprecated
    default GuildData joinGuild(UUID playerId, long guildId) { throw asyncOnly(); }
    /** @deprecated Guild writes are asynchronous; use {@link #leaveGuildAsync(UUID)}. */
    @Deprecated
    default void leaveGuild(UUID playerId) { throw asyncOnly(); }
    /** @deprecated Guild writes are asynchronous; use {@link #kickMemberAsync(long, UUID, UUID)}. */
    @Deprecated
    default void kickMember(long guildId, UUID playerId, UUID actorId) { throw asyncOnly(); }
    /** @deprecated Guild writes are asynchronous; use {@link #upgradeGuildAsync(long, UUID)}. */
    @Deprecated
    default void upgradeGuild(long guildId, UUID actorId) { throw asyncOnly(); }

    static IllegalStateException asyncOnly() {
        return new IllegalStateException("Guild API writes are asynchronous; use the corresponding *Async method");
    }
}

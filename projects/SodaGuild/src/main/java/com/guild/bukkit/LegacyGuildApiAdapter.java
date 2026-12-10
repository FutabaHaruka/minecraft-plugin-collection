package com.guild.bukkit;

import com.guild.api.GuildAPI;
import com.guild.api.GuildData;
import com.guild.api.event.GuildCreateEvent;
import com.guild.api.event.GuildDisbandEvent;
import com.guild.api.event.GuildJoinEvent;
import com.guild.api.event.GuildKickEvent;
import com.guild.api.event.GuildLeaveEvent;
import com.guild.api.event.GuildUpgradeEvent;
import com.guild.bukkit.service.AsyncGuildOperations;
import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.EconomyGateway;
import com.guild.bukkit.service.GuildUpgradeRules;
import com.guild.bukkit.service.GuildView;
import org.bukkit.Bukkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Main-thread API bridge. AsyncGuildOperations owns persistence and settlement,
 * and Bukkit events follow successful cache publication.
 */
public final class LegacyGuildApiAdapter implements GuildAPI {
    private final BukkitGuildService service;
    private final AsyncGuildOperations operations;
    private final EconomyGateway economy;
    private final GuildUpgradeRules upgradeRules;

    public LegacyGuildApiAdapter(BukkitGuildService service, AsyncGuildOperations operations,
                                 EconomyGateway economy, GuildUpgradeRules upgradeRules) {
        if (service == null || operations == null || economy == null || upgradeRules == null) {
            throw new NullPointerException("service, operations, economy and upgradeRules are required");
        }
        this.service = service;
        this.operations = operations;
        this.economy = economy;
        this.upgradeRules = upgradeRules;
    }

    @Override public Optional<GuildData> getGuildById(long guildId) { return data(service.findById(guildId)); }
    @Override public Optional<GuildData> getGuildByName(String name) { return data(service.findByName(name)); }
    @Override public Optional<GuildData> getGuildByMember(UUID playerId) { return data(service.findByMember(playerId)); }

    @Override
    public List<GuildData> getGuilds() {
        List<GuildData> result = new ArrayList<GuildData>();
        for (GuildView view : service.listGuilds()) result.add(GuildData.fromView(view));
        return result;
    }

    @Override
    public CompletableFuture<GuildData> createGuildAsync(final UUID ownerId, String name) {
        return start(() -> operations.create(ownerId, name).thenApply(view -> {
            GuildData data = GuildData.fromView(view);
            Bukkit.getPluginManager().callEvent(new GuildCreateEvent(data, ownerId));
            return data;
        }));
    }

    @Override
    public CompletableFuture<Void> disbandGuildAsync(final long guildId, final UUID actorId) {
        return start(() -> {
            GuildData data = GuildData.fromView(service.findById(guildId)
                    .orElseThrow(() -> new IllegalArgumentException("Guild not found")));
            return operations.disband(guildId).thenAccept(ignored ->
                    Bukkit.getPluginManager().callEvent(new GuildDisbandEvent(data, actorId)));
        });
    }

    @Override
    public CompletableFuture<GuildData> joinGuildAsync(final UUID playerId, final long guildId) {
        return start(() -> operations.join(playerId, guildId, false).thenApply(ignored -> {
            GuildData data = GuildData.fromView(service.findById(guildId)
                    .orElseThrow(() -> new IllegalStateException("Committed guild is missing from cache")));
            Bukkit.getPluginManager().callEvent(new GuildJoinEvent(data, playerId));
            return data;
        }));
    }

    @Override
    public CompletableFuture<Void> leaveGuildAsync(final UUID playerId) {
        return start(() -> {
            GuildData data = GuildData.fromView(service.findByMember(playerId)
                    .orElseThrow(() -> new IllegalArgumentException("Player has no guild")));
            return operations.leave(playerId).thenAccept(ignored ->
                    Bukkit.getPluginManager().callEvent(new GuildLeaveEvent(data, playerId)));
        });
    }

    @Override
    public CompletableFuture<Void> kickMemberAsync(final long guildId, final UUID playerId, final UUID actorId) {
        return start(() -> {
            GuildData data = GuildData.fromView(service.findById(guildId)
                    .orElseThrow(() -> new IllegalArgumentException("Guild not found")));
            return operations.kick(guildId, playerId).thenAccept(ignored ->
                    Bukkit.getPluginManager().callEvent(new GuildKickEvent(data, playerId, actorId)));
        });
    }

    @Override
    public CompletableFuture<GuildData> upgradeGuildAsync(final long guildId, final UUID actorId) {
        return start(() -> operations.upgrade(guildId, actorId, upgradeRules, economy).thenApply(view -> {
            GuildData data = GuildData.fromView(view);
            if (operations.canDispatchGuildEvent(guildId)) {
                Bukkit.getPluginManager().callEvent(new GuildUpgradeEvent(data, actorId));
            }
            return data;
        }));
    }

    @Deprecated
    @Override public GuildData createGuild(UUID ownerId, String name) { throw GuildAPI.asyncOnly(); }
    @Deprecated
    @Override public void disbandGuild(long guildId, UUID actorId) { throw GuildAPI.asyncOnly(); }
    @Deprecated
    @Override public GuildData joinGuild(UUID playerId, long guildId) { throw GuildAPI.asyncOnly(); }
    @Deprecated
    @Override public void leaveGuild(UUID playerId) { throw GuildAPI.asyncOnly(); }
    @Deprecated
    @Override public void kickMember(long guildId, UUID playerId, UUID actorId) { throw GuildAPI.asyncOnly(); }
    @Deprecated
    @Override public void upgradeGuild(long guildId, UUID actorId) { throw GuildAPI.asyncOnly(); }

    private <T> CompletableFuture<T> start(Supplier<CompletableFuture<T>> write) {
        try {
            return write.get();
        } catch (RuntimeException failure) {
            CompletableFuture<T> result = new CompletableFuture<T>();
            result.completeExceptionally(failure);
            return result;
        }
    }

    private Optional<GuildData> data(Optional<GuildView> view) {
        return view.isPresent() ? Optional.of(GuildData.fromView(view.get())) : Optional.<GuildData>empty();
    }
}

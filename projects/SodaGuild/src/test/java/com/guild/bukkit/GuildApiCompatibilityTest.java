package com.guild.bukkit;

import com.guild.api.GuildAPI;
import com.guild.api.GuildData;
import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.fail;

public class GuildApiCompatibilityTest {
    @Test
    public void deprecatedSynchronousWriteEntryPointsFailFast() {
        GuildAPI api = new StubApi();
        try {
            api.createGuild(UUID.randomUUID(), "AsyncOnly");
            fail("Expected synchronous write to fail fast");
        } catch (IllegalStateException expected) {
            // expected
        }
    }

    private static final class StubApi implements GuildAPI {
        @Override public Optional<GuildData> getGuildById(long guildId) { return Optional.empty(); }
        @Override public Optional<GuildData> getGuildByName(String name) { return Optional.empty(); }
        @Override public Optional<GuildData> getGuildByMember(UUID playerId) { return Optional.empty(); }
        @Override public List<GuildData> getGuilds() { return Collections.emptyList(); }
        @Override public CompletableFuture<GuildData> createGuildAsync(UUID ownerId, String name) { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<Void> disbandGuildAsync(long guildId, UUID actorId) { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<GuildData> joinGuildAsync(UUID playerId, long guildId) { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<Void> leaveGuildAsync(UUID playerId) { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<Void> kickMemberAsync(long guildId, UUID playerId, UUID actorId) { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<GuildData> upgradeGuildAsync(long guildId, UUID actorId) { return CompletableFuture.completedFuture(null); }
    }
}

package com.guild.bukkit.service;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

/** Pure unit tests: no Bukkit scheduler, server or persistence adapter is required. */
public class RequestRegistryTest {
    @Test
    public void requestRetainsGuildIdRatherThanGuildName() {
        RequestRegistry registry = new RequestRegistry(1_000L);
        UUID applicant = UUID.randomUUID();

        registry.requestJoin(applicant, 42L, 10L);

        RequestRegistry.PendingEntry request = registry.request(applicant, 11L);
        assertEquals(42L, request.getGuildId());
        assertEquals(applicant, request.getPlayerId());
    }

    @Test
    public void expiredInviteAndRequestAreRejectedAndRemoved() {
        RequestRegistry registry = new RequestRegistry(1_000L);
        UUID invited = UUID.randomUUID();
        UUID applicant = UUID.randomUUID();
        registry.invite(invited, 7L, 100L);
        registry.requestJoin(applicant, 7L, 100L);

        assertNull(registry.invitation(invited, 1_100L));
        assertNull(registry.request(applicant, 1_100L));
        assertEquals(0, registry.requestsForGuild(7L, 1_100L).size());
    }

    @Test
    public void rejectingAnOldGuildRequestPreservesTheNewRequest() {
        Guild first = new Guild(new GuildId(1L), new GuildName("First"), UUID.randomUUID());
        Guild second = new Guild(new GuildId(2L), new GuildName("Second"), UUID.randomUUID());
        first.setPublicGuild(false);
        second.setPublicGuild(false);
        BukkitGuildService service = new BukkitGuildService(new InMemoryGuildRepository(), () -> true);
        service.startWithLoaded(Arrays.asList(first, second));
        UUID applicant = UUID.randomUUID();
        service.requestJoin(applicant, 1L);
        service.cancelJoinRequest(applicant);
        service.requestJoin(applicant, 2L);

        assertThrows(GuildServiceException.class, () -> service.rejectJoinRequest(1L, applicant));
        assertEquals(2L, service.pendingRequest(applicant).getGuildId());
        service.rejectJoinRequest(2L, applicant);
        assertNull(service.pendingRequest(applicant));
    }

    @Test
    public void requestStillResolvesSameGuildIdAfterRename() {
        RequestRegistry registry = new RequestRegistry(1_000L);
        UUID applicant = UUID.randomUUID();
        long immutableGuildId = 913L;
        Guild guild = new Guild(new GuildId(immutableGuildId), new GuildName("旧名称"), UUID.randomUUID());
        registry.requestJoin(applicant, guild.getId().value(), 1L);

        guild.rename("新名称");
        List<RequestRegistry.PendingEntry> requests = registry.requestsForGuild(guild.getId().value(), 2L);

        assertEquals("新名称", guild.getName().getDisplay());
        assertEquals(1, requests.size());
        assertEquals(guild.getId().value(), requests.get(0).getGuildId());
    }
}

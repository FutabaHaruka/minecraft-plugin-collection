package com.guild.core;

import java.util.UUID;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

public class GuildTest {
    @Test
    public void transferKeepsExactlyOneOwnerAndSnapshotsAreDetached() {
        UUID originalOwner = UUID.randomUUID();
        UUID newOwner = UUID.randomUUID();
        Guild guild = new Guild(new GuildId(4L), new GuildName("Guild"), originalOwner);
        guild.addMember(newOwner);

        guild.transferOwnership(newOwner);
        Guild snapshot = guild.snapshot();

        assertEquals(newOwner, guild.getOwnerId());
        assertEquals(GuildRole.OWNER, guild.getMember(newOwner).getRole());
        assertEquals(GuildRole.DEPUTY, guild.getMember(originalOwner).getRole());
        assertNotSame(guild.getMember(newOwner), snapshot.getMember(newOwner));
        assertTrue(snapshot.hasPermission(newOwner, GuildPermissionKey.RENAME));
    }

    @Test
    public void recoveryFieldsSurviveCopyAndDomainChangesTouchTimestamp() {
        UUID owner = UUID.randomUUID();
        GuildMember restoredOwner = new GuildMember(owner, GuildRole.OWNER, MemberTitle.defaultTitle(), null,
                100L, 40L, 5L, 2_000L);
        Guild guild = new Guild(new GuildId(4L), new GuildName("Guild"), owner, "", 2, 100L, 20L,
                "", false, 50L, 1_000L, 1_500L, GuildPermissionSet.defaults(),
                java.util.Collections.singletonList(restoredOwner));

        Guild copy = guild.copy();
        assertEquals(1_000L, copy.getCreatedAt());
        assertEquals(1_500L, copy.getUpdatedAt());
        assertEquals(20L, copy.getDailyExperience());
        assertEquals(5L, copy.getMember(owner).getDailyContribution());
        assertEquals(2_000L, copy.getMember(owner).getMutedUntilEpochMillis());

        guild.setLevel(3);
        assertTrue(guild.getUpdatedAt() > 1_500L);
    }

    @Test(expected = IllegalStateException.class)
    public void ownerCannotBeRemoved() {
        Guild guild = new Guild(new GuildId(4L), new GuildName("Guild"), UUID.randomUUID());
        guild.removeMember(guild.getOwnerId());
    }

    @Test
    public void muteStatusUsesExpiryTimestamp() {
        GuildMember member = new GuildMember(UUID.randomUUID(), GuildRole.MEMBER, MemberTitle.defaultTitle(),
                null, 100L, 0L, 0L, 500L);

        assertTrue(member.isMutedAt(499L));
        assertFalse(member.isMutedAt(500L));
    }

    @Test
    public void nicknameNormalizesAndSurvivesGuildSnapshots() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        Guild guild = new Guild(new GuildId(4L), new GuildName("Guild"), owner);
        guild.addMember(member);

        guild.setMemberNickname(member, "  会员昵称  ");

        assertEquals("会员昵称", guild.getMember(member).getNickname());
        assertEquals("会员昵称", guild.copy().getMember(member).getNickname());
        guild.setMemberNickname(member, "clear");
        assertEquals("clear", guild.getMember(member).getNickname());
        guild.setMemberNickname(member, null);
        assertEquals(null, guild.getMember(member).getNickname());
    }
}

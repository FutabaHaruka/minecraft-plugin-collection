package com.guild.bukkit.placeholder;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class GuildDisplaySnapshotsTest {
    private static Guild guild(long id, String name, UUID owner) {
        return new Guild(new GuildId(id), new GuildName(name), owner);
    }

    private static GuildDisplaySnapshots snapshots(boolean tagEnabled) {
        return new GuildDisplaySnapshots("&8<", "&8>", "&7[{name}&7] ", "&7[{tag}&7] ", tagEnabled);
    }

    @Test
    public void everyMemberSharesOneImmutableDisplay() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        Guild guild = guild(7L, "&aSoda", owner);
        guild.setTag("&bTEA");
        guild.setLevel(3);
        guild.addMember(member);
        GuildDisplaySnapshots snapshots = snapshots(true);

        snapshots.publish(guild);

        GuildDisplaySnapshots.Display ownerDisplay = snapshots.find(owner);
        assertNotNull(ownerDisplay);
        assertSame(ownerDisplay, snapshots.find(member));
        assertEquals(7L, ownerDisplay.getGuildId());
        assertEquals("\u00a78<\u00a7aSoda\u00a78>", ownerDisplay.getName());
        assertEquals("Soda", ownerDisplay.getNamePlain());
        assertEquals("\u00a7a", ownerDisplay.getNameColor());
        assertEquals("\u00a7bTEA", ownerDisplay.getTag());
        assertEquals("\u00a7b", ownerDisplay.getTagColor());
        assertEquals("\u00a77[\u00a7bTEA\u00a77] \u00a7r", ownerDisplay.getChatPrefix());
        assertEquals(3, snapshots.level(member));
        assertEquals(2, snapshots.size());
    }

    @Test
    public void unchangedPublishKeepsTheSameInstance() {
        UUID owner = UUID.randomUUID();
        Guild guild = guild(7L, "&aSoda", owner);
        GuildDisplaySnapshots snapshots = snapshots(true);

        snapshots.publish(guild);
        GuildDisplaySnapshots.Display first = snapshots.find(owner);
        snapshots.publish(guild);

        assertSame(first, snapshots.find(owner));
    }

    @Test
    public void levelChangeRepublishesAndUntaggedGuildFallsBackToTheNameBlock() {
        UUID owner = UUID.randomUUID();
        Guild guild = guild(7L, "&aSoda", owner);
        GuildDisplaySnapshots snapshots = snapshots(true);
        snapshots.publish(guild);

        GuildDisplaySnapshots.Display before = snapshots.find(owner);
        assertEquals("", before.getTag());
        assertEquals("\u00a77[\u00a7aSoda\u00a77] \u00a7r", before.getChatPrefix());

        guild.setLevel(4);
        snapshots.publish(guild);

        GuildDisplaySnapshots.Display after = snapshots.find(owner);
        assertEquals(4, after.getLevel());
        assertEquals(0, snapshots.level(UUID.randomUUID()));
    }

    @Test
    public void disabledTagFeatureKeepsTheNameBlock() {
        UUID owner = UUID.randomUUID();
        Guild guild = guild(7L, "&aSoda", owner);
        guild.setTag("&bTEA");
        GuildDisplaySnapshots snapshots = snapshots(false);

        snapshots.publish(guild);

        assertEquals("\u00a7bTEA", snapshots.find(owner).getTag());
        assertEquals("\u00a77[\u00a7aSoda\u00a77] \u00a7r", snapshots.find(owner).getChatPrefix());
    }

    @Test
    public void membershipChangesArePublishedIncrementally() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        Guild guild = guild(7L, "&aSoda", owner);
        GuildDisplaySnapshots snapshots = snapshots(true);
        snapshots.publish(guild);

        guild.addMember(member);
        snapshots.publishMember(guild, member);
        assertSame(snapshots.find(owner), snapshots.find(member));

        guild.removeMember(member);
        snapshots.removeMember(guild, member);
        assertNull(snapshots.find(member));
        assertNotNull(snapshots.find(owner));
    }

    @Test
    public void aCommittedPublishPrunesMembersThatLeft() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        Guild guild = guild(7L, "&aSoda", owner);
        guild.addMember(member);
        GuildDisplaySnapshots snapshots = snapshots(true);
        snapshots.publish(guild);
        assertNotNull(snapshots.find(member));

        guild.removeMember(member);
        // The service observer only calls publish() on commit, so pruning must happen here too.
        snapshots.publish(guild);

        assertNull(snapshots.find(member));
        assertNotNull(snapshots.find(owner));
        assertEquals(1, snapshots.size());
    }

    @Test
    public void explicitTagColorOverridesInlineTagFormatting() {
        UUID owner = UUID.randomUUID();
        Guild guild = guild(7L, "&aSoda", owner);
        guild.setTag("&bTEA");
        guild.setTagColor("&c");
        GuildDisplaySnapshots snapshots = snapshots(true);

        snapshots.publish(guild);

        assertEquals("\u00a7cTEA", snapshots.find(owner).getTag());
        assertEquals("\u00a7c", snapshots.find(owner).getTagColor());
    }

    @Test
    public void disbandAndClearDropEveryMember() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        Guild first = guild(7L, "&aSoda", owner);
        first.addMember(member);
        UUID otherOwner = UUID.randomUUID();
        Guild second = guild(8L, "&bJuice", otherOwner);
        GuildDisplaySnapshots snapshots = snapshots(true);
        snapshots.publish(first);
        snapshots.publish(second);

        snapshots.remove(first);
        assertNull(snapshots.find(owner));
        assertNull(snapshots.find(member));
        assertNotNull(snapshots.find(otherOwner));

        snapshots.clear();
        assertNull(snapshots.find(otherOwner));
        assertEquals(0, snapshots.size());
    }

    @Test
    public void publishWithoutSnapshotsStillReportsNoGuild() {
        GuildDisplaySnapshots snapshots = snapshots(true);

        assertNull(snapshots.find(UUID.randomUUID()));
        assertEquals(0, snapshots.level(null));
    }
}

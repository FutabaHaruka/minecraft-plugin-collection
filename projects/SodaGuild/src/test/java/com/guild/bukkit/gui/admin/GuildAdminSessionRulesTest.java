package com.guild.bukkit.gui.admin;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure rules behind the admin panel's guarded chat input and versioned writes.
 *
 * <p>The panel closes its inventory before collecting chat text, so the level/profile
 * prompts must not require the page to still be open when the text arrives: what they
 * require is that the viewer still holds {@code guild.admin.edit}, the guild still
 * exists, and its committed version is still the one the page was rendered with.
 * These tests pin that decision table and the holder's render-time version without a
 * Bukkit server.</p>
 */
public class GuildAdminSessionRulesTest {

    @Test
    public void renderedVersionUsesCommittedUpdatedAtAndTreatsMissingGuildAsZero() {
        assertEquals(1710L, GuildAdminSessionRules.renderedVersion(
                new GuildAdminGateway.Timestamps(1600L, 1710L)));
        assertEquals(0L, GuildAdminSessionRules.renderedVersion(null));
    }

    @Test
    public void versionMatchesOnlyWhenTheGuildStillExistsAtExactlyTheRenderedVersion() {
        GuildAdminGateway.Timestamps atPage = new GuildAdminGateway.Timestamps(1600L, 1710L);
        assertTrue(GuildAdminSessionRules.matchesVersion(atPage, 1710L));

        // Someone committed in between: the page is stale and must be rejected.
        assertFalse(GuildAdminSessionRules.matchesVersion(new GuildAdminGateway.Timestamps(1600L, 1711L), 1710L));
        // The guild vanished: never treated as matching, even for a zero page version.
        assertFalse(GuildAdminSessionRules.matchesVersion(null, 0L));
        // A page rendered before any timestamp was readable can never prove freshness.
        assertFalse(GuildAdminSessionRules.matchesVersion(atPage, 0L));
    }

    @Test
    public void editSessionCheckOrderesPermissionThenExistenceThenFreshness() {
        assertNull("an editor with an existing guild at the rendered version may proceed",
                GuildAdminSessionRules.checkEditSession(true, true, true));

        assertEquals(GuildAdminSessionRules.Rejection.NO_PERMISSION,
                GuildAdminSessionRules.checkEditSession(false, true, true));
        assertEquals(GuildAdminSessionRules.Rejection.NOT_FOUND,
                GuildAdminSessionRules.checkEditSession(true, false, true));
        assertEquals(GuildAdminSessionRules.Rejection.STALE,
                GuildAdminSessionRules.checkEditSession(true, true, false));
    }

    @Test
    public void staleRefusalWinsOverMissingDetailsButNotOverRevokedPermission() {
        // Missing guild is more specific than a version mismatch.
        assertEquals(GuildAdminSessionRules.Rejection.NOT_FOUND,
                GuildAdminSessionRules.checkEditSession(true, false, false));
        // Revoked permission is always reported first, never silently swallowed.
        assertEquals(GuildAdminSessionRules.Rejection.NO_PERMISSION,
                GuildAdminSessionRules.checkEditSession(false, false, false));
    }

    @Test
    public void holderCarriesTheRenderVersionAcrossCopies() {
        UUID viewer = UUID.fromString("11111111-1111-4111-8111-111111111111");
        long version = 5000L;

        GuildAdminInventoryHolder detail = GuildAdminInventoryHolder.guild(viewer,
                GuildAdminInventoryHolder.Page.DETAIL, 42L).withVersion(version);
        assertEquals(version, detail.getVersion());
        assertEquals(42L, detail.getGuildId());

        // Copies made for paging or pending values must not lose the rendered version.
        assertEquals(version, detail.atIndex(2).getVersion());
        assertEquals(version, detail.withPending(Integer.valueOf(7), Long.valueOf(70L)).getVersion());
        assertEquals(version, detail.withQuery("x").getVersion());

        // Detail-level navigation and confirmation holders built from a versioned holder keep it.
        GuildAdminInventoryHolder level = GuildAdminInventoryHolder.guild(viewer,
                GuildAdminInventoryHolder.Page.LEVEL, 42L).withVersion(version)
                .withPending(Integer.valueOf(7), Long.valueOf(70L));
        assertEquals(version, level.getVersion());
        GuildAdminInventoryHolder confirm = GuildAdminInventoryHolder.confirming(viewer, 42L,
                GuildAdminInventoryHolder.Confirm.LEVEL, Integer.valueOf(7), Long.valueOf(70L), version);
        assertEquals(version, confirm.getVersion());
        GuildAdminInventoryHolder transfer = GuildAdminInventoryHolder.confirmingMember(viewer, 42L,
                UUID.fromString("22222222-2222-4222-8222-222222222222"),
                GuildAdminInventoryHolder.Confirm.TRANSFER, version);
        assertEquals(version, transfer.getVersion());
    }

    @Test
    public void holderWithoutExplicitVersionDefaultsToZeroSoFreshnessCannotBeClaimed() {
        UUID viewer = UUID.fromString("11111111-1111-4111-8111-111111111111");
        GuildAdminInventoryHolder detail = GuildAdminInventoryHolder.guild(viewer,
                GuildAdminInventoryHolder.Page.DETAIL, 42L);
        assertEquals(0L, detail.getVersion());
        assertFalse(GuildAdminSessionRules.matchesVersion(
                new GuildAdminGateway.Timestamps(1L, 1L), detail.getVersion()));
        assertNotNull(GuildAdminInventoryHolder.list(viewer, "", 0));
    }
}

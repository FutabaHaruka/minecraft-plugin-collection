package com.guild.core;

import org.junit.Test;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class GuildTagColorTest {
    private static Guild guild(String tag, String tagColor) {
        UUID owner = UUID.randomUUID();
        return new Guild(new GuildId(1L), new GuildName("ColorGuild"), owner, tag, tagColor,
                1, 0L, 0L, "", false, 0L, 1L, 1L, GuildPermissionSet.defaults(),
                Collections.singletonList(new GuildMember(owner, GuildRole.OWNER)));
    }

    @Test
    public void allSixteenColorsAreAcceptedAndUpperCasedInputIsNormalized() {
        for (int index = 0; index < LegacyColorCodec.COLORS.length(); index++) {
            String code = "&" + LegacyColorCodec.COLORS.charAt(index);
            assertTrue(code, LegacyColorCodec.isSingleColor(code));
        }
        assertTrue(LegacyColorCodec.isSingleColor("&A"));
        assertTrue(LegacyColorCodec.isSingleColor("&F"));
        assertFalse(LegacyColorCodec.isSingleColor("&k"));
        assertFalse(LegacyColorCodec.isSingleColor("&l"));
        assertFalse(LegacyColorCodec.isSingleColor("&r"));
        assertFalse(LegacyColorCodec.isSingleColor("&z"));
        assertFalse(LegacyColorCodec.isSingleColor("a"));
        assertFalse(LegacyColorCodec.isSingleColor("&aa"));
        assertFalse(LegacyColorCodec.isSingleColor(null));

        Guild guild = guild("&bTag", "");
        guild.setTagColor("&A");
        assertEquals("&a", guild.getTagColor());
        guild.setTagColor("&f");
        assertEquals("&f", guild.getTagColor());
    }

    @Test
    public void invalidOrLegacyInlineColorIsRejectedForUpdates() {
        Guild guild = guild("Tag", "");
        for (String invalid : new String[] { "&k", "&r", "red", "&7&a", "#ff0000", "&" }) {
            try {
                guild.setTagColor(invalid);
                fail("Expected rejection for " + invalid);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("&0"));
            }
        }
        assertEquals("", guild.getTagColor());
    }

    @Test
    public void explicitColorOverridesInlineFormattingAndClearRestoresIt() {
        Guild guild = guild("&cRed&lTag", "");
        assertEquals("&cRed&lTag", guild.getTagDisplay());
        assertEquals("&cRed&lTag", guild.getTag());

        guild.setTagColor("&e");
        assertEquals("&e", guild.getTagColor());
        assertEquals("&eRedTag", guild.getTagDisplay());
        // The stored inline formatting is retained so clearing the color restores the original look.
        assertEquals("&cRed&lTag", guild.getTag());

        guild.setTagColor(null);
        assertEquals("", guild.getTagColor());
        assertEquals("&cRed&lTag", guild.getTagDisplay());

        guild.setTagColor("&a");
        guild.setTagColor("  ");
        assertEquals("", guild.getTagColor());
        assertEquals("&cRed&lTag", guild.getTagDisplay());
    }

    @Test
    public void copyRetainsColorAndUnrelatedFields() {
        Guild guild = guild("&6Tag", "&d");
        UUID member = UUID.randomUUID();
        guild.addMember(member);
        guild.deposit(42L);
        guild.setMotd("&7Hello");
        guild.setLevel(4);
        guild.addExperience(11L);

        Guild copy = guild.copy();
        assertEquals("&d", copy.getTagColor());
        assertEquals("&dTag", copy.getTagDisplay());
        assertEquals(42L, copy.getBankBalance());
        assertEquals(4, copy.getLevel());
        assertEquals(11L, copy.getExperience());
        assertEquals("&7Hello", copy.getMotd());
        assertTrue(copy.hasMember(member));
    }

    @Test
    public void historicStoredColorsAreRestoredOrFallenBackToInlineFormatting() {
        assertEquals("&a", guild("Tag", "&a").getTagColor());
        assertEquals("&c", guild("Tag", "&C").getTagColor());
        assertEquals("&b", guild("Tag", "\u00a7b").getTagColor());
        assertEquals("&e", guild("Tag", "YELLOW").getTagColor());
        assertEquals("&f", guild("Tag", "white").getTagColor());
        assertEquals("", guild("Tag", "").getTagColor());
        assertEquals("", guild("Tag", null).getTagColor());
        // Unknown values fall back to the tag's own inline formatting instead of hiding it.
        assertEquals("", guild("&9Tag", "&k").getTagColor());
        assertEquals("&9Tag", guild("&9Tag", "&k").getTagDisplay());
        assertEquals("", guild("&9Tag", "nonsense").getTagColor());
    }

    @Test
    public void tagColorPermissionIsOptionalAndInheritsAdminUntilDelegated() {
        GuildPermissionSet defaults = GuildPermissionSet.defaults();
        // Existing guilds have no stored entry, so the effective threshold stays with ADMIN.
        assertEquals(GuildRole.OWNER, defaults.getMinimumRole(GuildPermissionKey.ADMIN));
        assertEquals(defaults.getMinimumRole(GuildPermissionKey.ADMIN),
                defaults.getMinimumRole(GuildPermissionKey.TAG_EDIT));
        assertFalse(defaults.isAllowed(GuildRole.DEPUTY, GuildPermissionKey.TAG_EDIT));

        Map<GuildPermissionKey, GuildRole> stored = new EnumMap<GuildPermissionKey, GuildRole>(GuildPermissionKey.class);
        stored.put(GuildPermissionKey.ADMIN, GuildRole.OWNER);
        GuildPermissionSet restored = new GuildPermissionSet(stored);
        assertFalse(restored.asMap().containsKey(GuildPermissionKey.TAG_EDIT));
        assertEquals(GuildRole.OWNER, restored.getMinimumRole(GuildPermissionKey.TAG_EDIT));

        // Delegating appearance alone must not widen other capabilities.
        restored.setMinimumRole(GuildPermissionKey.TAG_EDIT, GuildRole.DEPUTY);
        assertTrue(restored.isAllowed(GuildRole.DEPUTY, GuildPermissionKey.TAG_EDIT));
        assertTrue(restored.isAllowed(GuildRole.OWNER, GuildPermissionKey.TAG_EDIT));
        assertEquals(GuildRole.OWNER, restored.getMinimumRole(GuildPermissionKey.ADMIN));
        assertEquals(GuildRole.OWNER, restored.getMinimumRole(GuildPermissionKey.RENAME));
        assertFalse(restored.isAllowed(GuildRole.DEPUTY, GuildPermissionKey.ADMIN));
    }
}

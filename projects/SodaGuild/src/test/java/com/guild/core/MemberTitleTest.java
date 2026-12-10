package com.guild.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class MemberTitleTest {
    @Test
    public void rendersCustomTitleWithValidatedFormatting() {
        MemberTitle title = new MemberTitle("Knight", "&A&L");

        assertEquals("Knight", title.getCustomText());
        assertEquals("&a&l", title.getFormatting());
        assertEquals("\u00a7a\u00a7lKnight", title.renderLegacy(GuildRole.MEMBER));
    }

    @Test
    public void clearReturnsRoleFallback() {
        MemberTitle title = new MemberTitle("Knight").cleared();

        assertTrue(title.isDefault());
        assertEquals("Owner", title.renderLegacy(GuildRole.OWNER));
    }

    @Test(expected = IllegalArgumentException.class)
    public void formattingCannotContainVisibleText() {
        new MemberTitle("Knight", "&aPrefix");
    }
}

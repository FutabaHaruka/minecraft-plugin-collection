package com.guild.bukkit.placeholder;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GuildChatFormatsTest {
    @Test
    public void expandReplacesTokensOnceAndNeverRecurses() {
        assertEquals("\u00a77[\u00a7aTEA\u00a77]", GuildChatFormats.expand("&7[{tag}&7]", "Soda", "\u00a7aTEA"));
        // A guild name that literally contains a token must not be expanded again.
        assertEquals("\u00a77[{tag}\u00a77]", GuildChatFormats.expand("&7[{name}&7]", "{tag}", "TEA"));
        assertEquals("\u00a77[\u00a77]", GuildChatFormats.expand("&7[{name}&7]", "", ""));
    }

    @Test
    public void expandKeepsUnknownTokensAndInvalidCodes() {
        assertEquals("\u00a77[{player}]\u00a77", GuildChatFormats.expand("&7[{player}]&7", "Soda", "TEA"));
        assertEquals("&g\u00a7aX", GuildChatFormats.expand("&g&aX", "Soda", "TEA"));
        assertEquals("", GuildChatFormats.expand(null, "Soda", "TEA"));
    }

    @Test
    public void translateAcceptsBothMarkersAndDropsInvalidSectionSigns() {
        assertEquals("\u00a7aHello \u00a7lWorld", GuildChatFormats.translate("&aHello &lWorld"));
        assertEquals("\u00a7aHello", GuildChatFormats.translate("\u00a7aHello"));
        assertEquals("zHello", GuildChatFormats.translate("\u00a7zHello"));
        assertEquals("", GuildChatFormats.translate(null));
    }

    @Test
    public void visibleTextIgnoresFormattingAndWhitespace() {
        assertFalse(GuildChatFormats.hasVisibleText(""));
        assertFalse(GuildChatFormats.hasVisibleText(null));
        assertFalse(GuildChatFormats.hasVisibleText("\u00a77  "));
        assertFalse(GuildChatFormats.hasVisibleText("&r"));
        assertTrue(GuildChatFormats.hasVisibleText("\u00a77[x]\u00a77"));
    }

    @Test
    public void firstColorSkipsStyleCodes() {
        assertEquals("\u00a7a", GuildChatFormats.firstColor("&l&aName"));
        assertEquals("", GuildChatFormats.firstColor("&lName"));
        assertEquals("\u00a7b", GuildChatFormats.firstColor("\u00a7bTEA"));
        assertEquals("", GuildChatFormats.firstColor(""));
    }

    @Test
    public void chatPrefixUsesTagBlockOnlyWhenTagIsVisibleAndEnabled() {
        String withTag = GuildChatFormats.chatPrefix("&7[{name}&7] ", "&7[{tag}&7] ", true, "\u00a7aSoda", "\u00a7bTEA");
        assertEquals("\u00a77[\u00a7bTEA\u00a77] \u00a7r", withTag);

        String noTag = GuildChatFormats.chatPrefix("&7[{name}&7] ", "&7[{tag}&7] ", true, "\u00a7aSoda", "");
        assertEquals("\u00a77[\u00a7aSoda\u00a77] \u00a7r", noTag);

        String disabled = GuildChatFormats.chatPrefix("&7[{name}&7] ", "&7[{tag}&7] ", false, "\u00a7aSoda", "\u00a7bTEA");
        assertEquals("\u00a77[\u00a7aSoda\u00a77] \u00a7r", disabled);
    }

    @Test
    public void chatPrefixStaysBlankWithoutVisibleContentAndNeverDoublesTheReset() {
        assertEquals("", GuildChatFormats.chatPrefix("", "", true, "\u00a7aSoda", "\u00a7bTEA"));
        assertEquals("", GuildChatFormats.chatPrefix("&7", "&7", true, "\u00a7aSoda", "\u00a7bTEA"));
        assertEquals("", GuildChatFormats.chatPrefix("   ", null, true, "\u00a7aSoda", ""));
        assertEquals("\u00a77[\u00a7aSoda\u00a77]\u00a7r",
                GuildChatFormats.chatPrefix("&7[{name}&7]&r", "&7[{tag}&7] ", true, "\u00a7aSoda", ""));
    }
}

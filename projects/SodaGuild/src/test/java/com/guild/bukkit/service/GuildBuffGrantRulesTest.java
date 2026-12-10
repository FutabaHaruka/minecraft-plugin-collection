package com.guild.bukkit.service;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GuildBuffGrantRulesTest {
    @Test
    public void substitutesEveryKnownPlaceholderOnce() {
        String rendered = BuffCommandTemplate.render("/eco give %player% 100", "Steve", "Soda", 4);
        assertEquals("eco give Steve 100", rendered);
        assertEquals("guild Soda level 4", BuffCommandTemplate.render("guild %guild% level %level%", "Steve", "Soda", 4));
    }

    @Test
    public void neverRescansInsertedValues() {
        // A guild literally named %player% must not be substituted a second time.
        assertEquals("say %player%", BuffCommandTemplate.render("say %guild%", "Steve", "%player%", 1));
        assertEquals("say Steve", BuffCommandTemplate.render("say %guild%", "%guild%", "Steve", 1));
    }

    @Test
    public void leavesUnknownTokensIntact() {
        assertEquals("say 100% %unknown%", BuffCommandTemplate.render("say 100% %unknown%", "Steve", "Soda", 2));
    }

    @Test
    public void stripsColourCodesAndControlCharactersFromPlayerText() {
        assertEquals("Soda", BuffCommandTemplate.sanitize("&cSoda"));
        assertEquals("ab", BuffCommandTemplate.sanitize("a\nb"));
        assertEquals("", BuffCommandTemplate.sanitize(null));
        assertEquals("eco give Steve 1",
                BuffCommandTemplate.render("eco give %player% 1", "Ste\u00a7cve", "Soda", 1));
    }

    @Test
    public void dropsLeadingSlashSoTheConsoleSenderParsesTheCommand() {
        assertEquals("say hi", BuffCommandTemplate.render("  /say hi  ", "Steve", "Soda", 1));
    }

    @Test
    public void neverWeakensStrongerOrLongerExistingEffects() {
        assertTrue(BuffPotionPolicy.shouldApply(1, 200, 0, 20));
        assertTrue(BuffPotionPolicy.shouldApply(1, 200, 1, 200));
        assertTrue(BuffPotionPolicy.shouldApply(1, 200, 1, 100));
        assertFalse(BuffPotionPolicy.shouldApply(1, 200, 2, 20));
        assertFalse(BuffPotionPolicy.shouldApply(1, 200, 1, 201));
    }
}

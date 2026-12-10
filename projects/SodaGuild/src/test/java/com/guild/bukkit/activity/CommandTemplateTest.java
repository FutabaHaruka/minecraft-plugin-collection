package com.guild.bukkit.activity;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CommandTemplateTest {
    private static final UUID PLAYER = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");

    @Test
    public void replacesEverySupportedPlaceholder() {
        CommandTemplate template = CommandTemplate.parse("say %player% %uuid% tier %tier% guild %guild_id%");
        assertEquals("say Alex " + PLAYER + " tier 3 guild 42",
                template.render("Alex", PLAYER, 3, 42L));
    }

    @Test
    public void rejectsUnknownPlaceholder() {
        try {
            CommandTemplate.parse("say %guild_name%");
            fail("an unsupported placeholder must be rejected at parse time");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("%guild_name%"));
        }
    }

    @Test
    public void rejectsBlankTemplate() {
        try {
            CommandTemplate.parse("   ");
            fail("a blank template must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("command"));
        }
    }

    /** A substituted value is never re-expanded: this is the single-pass guarantee. */
    @Test
    public void doesNotReExpandSubstitutedValues() {
        CommandTemplate template = CommandTemplate.parse("say %player%");
        assertEquals("say %tier%", template.render("%tier%", PLAYER, 9, 1L));
    }

    @Test
    public void keepsATrailingPercentAsLiteralText() {
        CommandTemplate template = CommandTemplate.parse("eco give %player% 50%");
        assertEquals("eco give Alex 50%", template.render("Alex", PLAYER, 1, 1L));
    }

    @Test
    public void acceptsAdjacentPlaceholders() {
        CommandTemplate template = CommandTemplate.parse("%tier%%guild_id%");
        assertEquals("710", template.render("Alex", PLAYER, 7, 10L));
    }

    @Test
    public void exposesTheTrimmedRawTemplate() {
        assertEquals("say hi", CommandTemplate.parse("  say hi  ").getRaw());
    }

    @Test
    public void rendersMissingPlayerNameAsEmpty() {
        assertEquals("say  tier 1", CommandTemplate.parse("say %player% tier %tier%")
                .render(null, PLAYER, 1, 0L));
    }
}

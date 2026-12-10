package com.guild.bukkit.gui.admin;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Bounds and parsing rules for values an administrator types into the panel.
 *
 * <p>Every rejected value must come back as {@code null} so the caller can explain the
 * reason instead of forwarding an unchecked number to an audited write, and the
 * experience delta must saturate rather than overflow or go negative.</p>
 */
public class GuildAdminValuesTest {

    @Test
    public void levelIsAcceptedOnlyInsideTheConfiguredRange() {
        assertEquals(Integer.valueOf(1), GuildAdminValues.parseLevel("1", 1, 100));
        assertEquals(Integer.valueOf(100), GuildAdminValues.parseLevel(" 100 ", 1, 100));
        assertEquals(Integer.valueOf(42), GuildAdminValues.parseLevel("+42", 1, 100));
        assertNull(GuildAdminValues.parseLevel("0", 1, 100));
        assertNull(GuildAdminValues.parseLevel("101", 1, 100));
        assertNull(GuildAdminValues.parseLevel("-3", 1, 100));
        assertNull(GuildAdminValues.parseLevel("", 1, 100));
        assertNull(GuildAdminValues.parseLevel(null, 1, 100));
        assertNull(GuildAdminValues.parseLevel("12a", 1, 100));
        assertNull(GuildAdminValues.parseLevel("1.5", 1, 100));
    }

    @Test
    public void experienceMustBeNonNegative() {
        assertEquals(Long.valueOf(0L), GuildAdminValues.parseExperience("0"));
        assertEquals(Long.valueOf(250L), GuildAdminValues.parseExperience("250"));
        assertNull(GuildAdminValues.parseExperience("-1"));
        assertNull(GuildAdminValues.parseExperience("abc"));
        assertNull(GuildAdminValues.parseExperience(""));
        assertNull(GuildAdminValues.parseExperience(null));
    }

    @Test
    public void deltaRejectsZeroBecauseItChangesNothing() {
        assertEquals(Long.valueOf(50L), GuildAdminValues.parseDelta("50"));
        assertEquals(Long.valueOf(-50L), GuildAdminValues.parseDelta("-50"));
        assertNull(GuildAdminValues.parseDelta("0"));
        assertNull(GuildAdminValues.parseDelta("+0"));
        assertNull(GuildAdminValues.parseDelta("x"));
    }

    @Test
    public void guildIdMustBePositive() {
        assertEquals(Long.valueOf(7L), GuildAdminValues.parseGuildId("7"));
        assertNull(GuildAdminValues.parseGuildId("0"));
        assertNull(GuildAdminValues.parseGuildId("-7"));
        assertNull(GuildAdminValues.parseGuildId("seven"));
    }

    @Test
    public void applyDeltaKeepsExperienceNonNegative() {
        assertEquals(80L, GuildAdminValues.applyDelta(100L, -20L));
        assertEquals(0L, GuildAdminValues.applyDelta(10L, -500L));
        assertEquals(100L, GuildAdminValues.applyDelta(100L, 0L));
        assertEquals(0L, GuildAdminValues.applyDelta(-5L, 0L));
    }

    @Test
    public void applyDeltaSaturatesInsteadOfOverflowing() {
        assertEquals(Long.MAX_VALUE, GuildAdminValues.applyDelta(Long.MAX_VALUE - 1L, 100L));
        assertEquals(0L, GuildAdminValues.applyDelta(5L, Long.MIN_VALUE));
    }

    @Test
    public void parseLongRejectsNumbersOutsideTheLongRange() {
        assertNull(GuildAdminValues.parseLong("99999999999999999999"));
        assertEquals(Long.valueOf(Long.MAX_VALUE), GuildAdminValues.parseLong("9223372036854775807"));
    }
}

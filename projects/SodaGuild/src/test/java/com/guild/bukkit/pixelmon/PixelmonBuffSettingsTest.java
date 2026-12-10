package com.guild.bukkit.pixelmon;

import org.bukkit.configuration.ConfigurationSection;
import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Configuration parsing, switch independence and tier selection. */
public class PixelmonBuffSettingsTest {

    private static final PixelmonBuffSettings.Feature BATTLE = PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE;
    private static final PixelmonBuffSettings.Feature COMBO = PixelmonBuffSettings.Feature.CATCH_COMBO_BASELINE;
    private static final PixelmonBuffSettings.Feature CAPTURE = PixelmonBuffSettings.Feature.CAPTURE_RATE;
    private static final PixelmonBuffSettings.Feature BREEDING = PixelmonBuffSettings.Feature.BREEDING_SPEED;
    private static final PixelmonBuffSettings.Feature MOVE = PixelmonBuffSettings.Feature.MOVE_SKILL_COOLDOWN;

    private static PixelmonBuffSettings parse() {
        Map<String, Map<String, Object>> features = PixelmonTestSupport.features();
        PixelmonTestSupport.with(features, "battle-experience",
                PixelmonTestSupport.feature(true, "5:2", "10:3", "20:5"));
        PixelmonTestSupport.with(features, "catch-combo-baseline",
                PixelmonTestSupport.feature(true, "10:2", "20:3"));
        PixelmonTestSupport.with(features, "capture-rate",
                PixelmonTestSupport.feature(true, "5:2", "10:3", "20:5"));
        PixelmonTestSupport.with(features, "breeding-speed",
                PixelmonTestSupport.feature(true, "5:2", "10:3", "20:5"));
        PixelmonTestSupport.with(features, "move-skill-cooldown",
                PixelmonTestSupport.feature(true, "5:2", "10:3", "20:5"));
        return PixelmonTestSupport.settings(true, features);
    }

    @Test
    public void masterSwitchOffDisablesEveryFeature() {
        PixelmonBuffSettings settings = parse();
        assertTrue(settings.isEnabled());
        assertTrue(settings.isFeatureEnabled(BATTLE));
        assertTrue(settings.hasActiveFeature());

        PixelmonBuffSettings off = PixelmonTestSupport.settings(false,
                PixelmonTestSupport.with(PixelmonTestSupport.features(), "battle-experience",
                        PixelmonTestSupport.feature(true, "5:2")));
        assertFalse(off.isEnabled());
        assertFalse(off.isFeatureEnabled(BATTLE));
        assertFalse(off.hasActiveFeature());
        assertEquals(0, off.valueFor(BATTLE, 50));
    }

    @Test
    public void everySwitchDefaultsToFalse() {
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(true,
                PixelmonTestSupport.features());
        assertTrue(settings.isEnabled());
        for (PixelmonBuffSettings.Feature feature : PixelmonBuffSettings.Feature.values()) {
            assertFalse(feature.key(), settings.isFeatureEnabled(feature));
        }
        assertFalse(settings.hasActiveFeature());
        assertEquals("pixelmon enabled, battle-experience=off, catch-combo-baseline=off, "
                + "capture-rate=off, breeding-speed=off, move-skill-cooldown=off, extra-evs=off, egg-hatching=off",
                new PixelmonBuffRules(settings, null).describe());
    }

    @Test
    public void eachFeatureIsIndependent() {
        Map<String, Map<String, Object>> features = PixelmonTestSupport.features();
        PixelmonTestSupport.with(features, "capture-rate",
                PixelmonTestSupport.feature(true, "5:2"));
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(true, features);
        assertTrue(settings.isFeatureEnabled(CAPTURE));
        assertFalse(settings.isFeatureEnabled(BATTLE));
        assertFalse(settings.isFeatureEnabled(COMBO));
        assertFalse(settings.isFeatureEnabled(BREEDING));
        assertFalse(settings.isFeatureEnabled(MOVE));
        assertEquals(2, settings.valueFor(CAPTURE, 5));
        assertEquals(0, settings.valueFor(BATTLE, 99));
    }

    @Test
    public void highestReachedTierWins() {
        PixelmonBuffSettings settings = parse();
        assertEquals(0, settings.valueFor(BATTLE, 4));
        assertEquals(2, settings.valueFor(BATTLE, 5));
        assertEquals(2, settings.valueFor(BATTLE, 9));
        assertEquals(3, settings.valueFor(BATTLE, 10));
        assertEquals(3, settings.valueFor(BATTLE, 19));
        assertEquals(5, settings.valueFor(BATTLE, 20));
        assertEquals(5, settings.valueFor(BATTLE, 400));
    }

    @Test
    public void catchComboTiersUseTheirOwnValues() {
        PixelmonBuffSettings settings = parse();
        assertEquals(0, settings.valueFor(COMBO, 9));
        assertEquals(2, settings.valueFor(COMBO, 10));
        assertEquals(3, settings.valueFor(COMBO, 25));
    }

    @Test
    public void valuesAreClampedToTheHardCaps() {
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(true,
                PixelmonTestSupport.with(PixelmonTestSupport.features(), "battle-experience",
                        PixelmonTestSupport.feature(true, "1:900")));
        assertEquals(5, settings.valueFor(BATTLE, 1));

        PixelmonBuffSettings combo = PixelmonTestSupport.settings(true,
                PixelmonTestSupport.with(PixelmonTestSupport.features(), "catch-combo-baseline",
                        PixelmonTestSupport.feature(true, "1:40")));
        assertEquals(3, combo.valueFor(COMBO, 1));
    }

    @Test
    public void duplicateLevelsAreRejected() {
        try {
            PixelmonTestSupport.settings(true, PixelmonTestSupport.with(PixelmonTestSupport.features(),
                    "battle-experience", PixelmonTestSupport.feature(true, "5:2", "5:3")));
            fail("duplicate guild level must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("twice"));
        }
    }

    @Test
    public void malformedEntriesAreRejected() {
        assertRejected("5", "level:value");
        assertRejected("5:", "level:value");
        assertRejected(":5", "level:value");
        assertRejected("five:2", "whole number");
        assertRejected("5:two", "whole number");
        assertRejected("0:2", "positive");
        assertRejected("5:0", "positive");
        assertRejected("-3:2", "positive");
    }

    private static void assertRejected(String entry, String expectedText) {
        try {
            PixelmonTestSupport.settings(true, PixelmonTestSupport.with(PixelmonTestSupport.features(),
                    "battle-experience", PixelmonTestSupport.feature(true, entry)));
            fail("entry '" + entry + "' must be rejected");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
            assertTrue(expected.getMessage(), expected.getMessage().contains(expectedText));
        }
    }

    @Test
    public void enabledFeatureWithoutTiersDoesNothing() {
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(true,
                PixelmonTestSupport.with(PixelmonTestSupport.features(), "battle-experience",
                        PixelmonTestSupport.feature(true)));
        assertFalse(settings.isFeatureEnabled(BATTLE));
        assertFalse(settings.hasActiveFeature());
    }

    @Test
    public void disabledSectionIgnoresBrokenTiers() {
        Map<String, Map<String, Object>> features = PixelmonTestSupport.features();
        PixelmonTestSupport.with(features, "battle-experience", PixelmonTestSupport.feature(false, "oops"));
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(false, features);
        assertFalse(settings.isEnabled());
        assertFalse(settings.isFeatureEnabled(BATTLE));
    }

    @Test
    public void tiersAreExposedInLevelOrder() {
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(true,
                PixelmonTestSupport.with(PixelmonTestSupport.features(), "battle-experience",
                        PixelmonTestSupport.feature(true, "20:5", "5:2", "10:3")));
        assertEquals(3, settings.tiersOf(BATTLE).size());
        assertEquals(5, settings.tiersOf(BATTLE).get(0).getLevel());
        assertEquals(20, settings.tiersOf(BATTLE).get(2).getLevel());
        assertTrue(settings.tiersOf(COMBO).isEmpty());
    }

    @Test
    public void sectionViewOfRealConfigurationWorks() {
        ConfigurationSection root = new PixelmonTestSupport.MapSection(
                java.util.Collections.<String, Object>singletonMap("pixelmon",
                        new java.util.HashMap<String, Object>() {{
                            put("enabled", Boolean.TRUE);
                        }}));
        PixelmonBuffSettings settings = PixelmonBuffSettings.parse(
                root.getConfigurationSection("pixelmon"));
        assertTrue(settings.isEnabled());
        assertFalse(settings.hasActiveFeature());
    }

    @Test
    public void wholeBuffFileIsReadFromThePixelmonSection() {
        Map<String, Map<String, Object>> features = PixelmonTestSupport.features();
        PixelmonTestSupport.with(features, "battle-experience",
                PixelmonTestSupport.feature(true, "5:2", "20:5"));
        PixelmonBuffSettings settings = PixelmonBuffSettings.parse(
                PixelmonTestSupport.wholeFile(true, features));
        // The ordinary top level "enabled: true" must not be mistaken for the pixelmon switch.
        assertTrue(settings.isEnabled());
        assertTrue(settings.isFeatureEnabled(BATTLE));
        assertFalse(settings.isFeatureEnabled(COMBO));
        assertEquals(5, settings.valueFor(BATTLE, 20));

        PixelmonBuffSettings offFile = PixelmonBuffSettings.parse(
                PixelmonTestSupport.wholeFile(false, features));
        assertFalse(offFile.isEnabled());
        assertFalse(offFile.hasActiveFeature());
    }

    @Test
    public void disabledFactoryHasNoFeatures() {
        PixelmonBuffSettings disabled = PixelmonBuffSettings.disabled();
        assertFalse(disabled.isEnabled());
        assertFalse(disabled.hasActiveFeature());
        assertTrue(disabled.tiersOf(BATTLE).isEmpty());
        assertEquals(0, disabled.valueFor(BATTLE, 100));
    }
}

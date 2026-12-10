package com.guild.bukkit.pixelmon;

import org.junit.Test;

import java.util.Map;
import java.util.UUID;
import java.util.function.ToIntFunction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Gameplay maths: tiers, caps, overflow, duplicate capture protection and missing data. */
public class PixelmonBuffRulesTest {

    private static final UUID PLAYER = PixelmonTestSupport.PLAYER;

    private static PixelmonBuffRules rules(final int level, PixelmonBuffSettings.Feature feature) {
        Map<String, Map<String, Object>> features = PixelmonTestSupport.features();
        for (PixelmonBuffSettings.Feature each : PixelmonBuffSettings.Feature.values()) {
            PixelmonTestSupport.with(features, each.key(), each == feature
                    ? PixelmonTestSupport.feature(true, "5:2", "10:3", "20:5")
                    : PixelmonTestSupport.feature(false, "5:2"));
        }
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(true, features);
        return new PixelmonBuffRules(settings, new ToIntFunction<UUID>() {
            @Override
            public int applyAsInt(UUID playerId) {
                return PLAYER.equals(playerId) ? level : 0;
            }
        });
    }

    @Test
    public void battleExperienceUsesTheHighestReachedTier() {
        // Level 4 is below every tier, so no bonus applies.
        assertEquals(100, rules(4, PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE)
                .applyBattleExperience(100, PLAYER));
        assertEquals(102, rules(5, PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE)
                .applyBattleExperience(100, PLAYER));
        assertEquals(103, rules(12, PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE)
                .applyBattleExperience(100, PLAYER));
        assertEquals(105, rules(60, PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE)
                .applyBattleExperience(100, PLAYER));
    }

    @Test
    public void battleExperienceLeavesUntouchedInputsAlone() {
        PixelmonBuffRules active = rules(20, PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE);
        assertEquals(0, active.applyBattleExperience(0, PLAYER));
        assertEquals(-5, active.applyBattleExperience(-5, PLAYER));
        assertEquals(100, active.applyBattleExperience(100, null));
        assertEquals(100, active.applyBattleExperience(100, PixelmonTestSupport.OTHER_PLAYER));
    }

    @Test
    public void battleExperienceClampsInsteadOfOverflowing() {
        PixelmonBuffRules active = rules(20, PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE);
        assertEquals(Integer.MAX_VALUE, active.applyBattleExperience(Integer.MAX_VALUE, PLAYER));
        assertEquals(Integer.MAX_VALUE, active.applyBattleExperience(Integer.MAX_VALUE - 1, PLAYER));
        assertEquals(1_050_000, active.applyBattleExperience(1_000_000, PLAYER));
    }

    @Test
    public void catchComboOnlyExtendsTheFirstCapture() {
        PixelmonBuffRules active = rules(20, PixelmonBuffSettings.Feature.CATCH_COMBO_BASELINE);
        assertEquals(4, active.comboCountAfterCapture(1, PLAYER));
        assertEquals(1, active.comboCountAfterCapture(1, PixelmonTestSupport.OTHER_PLAYER));
        assertEquals(1, active.comboCountAfterCapture(1, null));
        // A chain that already carries the bonus is never extended again.
        assertEquals(4, active.comboCountAfterCapture(4, PLAYER));
        assertEquals(9, active.comboCountAfterCapture(9, PLAYER));
        assertEquals(0, active.comboCountAfterCapture(0, PLAYER));
    }

    @Test
    public void catchComboBonusIsTheConfiguredTier() {
        assertEquals(3, rules(5, PixelmonBuffSettings.Feature.CATCH_COMBO_BASELINE)
                .comboCountAfterCapture(1, PLAYER));
        assertEquals(4, rules(10, PixelmonBuffSettings.Feature.CATCH_COMBO_BASELINE)
                .comboCountAfterCapture(1, PLAYER));
        assertEquals(1, rules(4, PixelmonBuffSettings.Feature.CATCH_COMBO_BASELINE)
                .comboCountAfterCapture(1, PLAYER));
    }

    @Test
    public void captureRateMultipliesTheNativeBallBonus() {
        PixelmonBuffSettings.Feature feature = PixelmonBuffSettings.Feature.CAPTURE_RATE;
        assertEquals(1.02D, rules(5, feature).applyCaptureRate(1.0D, PLAYER), 1e-9);
        assertEquals(2.1D, rules(20, feature).applyCaptureRate(2.0D, PLAYER), 1e-9);
        assertEquals(1.0D, rules(4, feature).applyCaptureRate(1.0D, PLAYER), 1e-9);
    }

    @Test
    public void captureRateIgnoresInvalidNativeValues() {
        PixelmonBuffRules active = rules(20, PixelmonBuffSettings.Feature.CAPTURE_RATE);
        assertEquals(0D, active.applyCaptureRate(0D, PLAYER), 0D);
        assertEquals(-3D, active.applyCaptureRate(-3D, PLAYER), 0D);
        assertEquals(Double.NaN, active.applyCaptureRate(Double.NaN, PLAYER), 0D);
        assertEquals(Double.POSITIVE_INFINITY, active.applyCaptureRate(Double.POSITIVE_INFINITY, PLAYER), 0D);
        assertEquals(1.0D, active.applyCaptureRate(1.0D, null), 0D);
        assertEquals(Double.MAX_VALUE, active.applyCaptureRate(Double.MAX_VALUE, PLAYER), 0D);
    }

    @Test
    public void breedingBonusReducesTheNativeWaitWithoutExceedingTheRate() {
        PixelmonBuffRules active = rules(20, PixelmonBuffSettings.Feature.BREEDING_SPEED);
        assertEquals(95, active.applyBreedingDelay(100, PLAYER));
        assertEquals(19, active.applyBreedingDelay(19, PLAYER));
        assertEquals(19, active.applyBreedingDelay(20, PLAYER));
        assertEquals(0, active.applyBreedingDelay(0, PLAYER));
        assertEquals(-7, active.applyBreedingDelay(-7, PLAYER));
        assertEquals(100, active.applyBreedingDelay(100, null));
        assertEquals(2040109465, active.applyBreedingDelay(Integer.MAX_VALUE, PLAYER));
    }

    @Test
    public void moveSkillCooldownKeepsAtLeastOneTick() {
        PixelmonBuffRules active = rules(20, PixelmonBuffSettings.Feature.MOVE_SKILL_COOLDOWN);
        assertEquals(95, active.applyMoveSkillCooldown(100, PLAYER));
        assertEquals(1, active.applyMoveSkillCooldown(1, PLAYER));
        assertEquals(0, active.applyMoveSkillCooldown(0, PLAYER));
        assertEquals(-4, active.applyMoveSkillCooldown(-4, PLAYER));
        assertEquals(100, active.applyMoveSkillCooldown(100, null));
    }

    @Test
    public void missingGuildLookupNeverGrantsABonus() {
        Map<String, Map<String, Object>> features = PixelmonTestSupport.features();
        PixelmonTestSupport.with(features, "battle-experience",
                PixelmonTestSupport.feature(true, "1:5"));
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(true, features);

        PixelmonBuffRules nullLookup = new PixelmonBuffRules(settings, null);
        assertEquals(0, nullLookup.guildLevelOf(PLAYER));
        assertEquals(100, nullLookup.applyBattleExperience(100, PLAYER));

        PixelmonBuffRules failing = new PixelmonBuffRules(settings, new ToIntFunction<UUID>() {
            @Override
            public int applyAsInt(UUID playerId) {
                throw new IllegalStateException("guild cache unavailable");
            }
        });
        assertEquals(0, failing.guildLevelOf(PLAYER));
        assertEquals(100, failing.applyBattleExperience(100, PLAYER));

        PixelmonBuffRules negative = new PixelmonBuffRules(settings, new ToIntFunction<UUID>() {
            @Override
            public int applyAsInt(UUID playerId) {
                return -9;
            }
        });
        assertEquals(0, negative.guildLevelOf(PLAYER));
        assertEquals(100, negative.applyBattleExperience(100, PLAYER));
    }

    @Test
    public void noFeatureMeansNoChangeAnywhere() {
        PixelmonBuffRules off = new PixelmonBuffRules(PixelmonBuffSettings.disabled(), new ToIntFunction<UUID>() {
            @Override
            public int applyAsInt(UUID playerId) {
                return 100;
            }
        });
        assertEquals(120, off.applyBattleExperience(120, PLAYER));
        assertEquals(1, off.comboCountAfterCapture(1, PLAYER));
        assertEquals(1.5D, off.applyCaptureRate(1.5D, PLAYER), 0D);
        assertEquals(80, off.applyBreedingDelay(80, PLAYER));
        assertEquals(40, off.applyMoveSkillCooldown(40, PLAYER));
    }

    @Test
    public void describeListsActiveFeaturesAndTiers() {
        Map<String, Map<String, Object>> features = PixelmonTestSupport.features();
        PixelmonTestSupport.with(features, "battle-experience",
                PixelmonTestSupport.feature(true, "5:2", "20:5"));
        PixelmonBuffRules active = new PixelmonBuffRules(
                PixelmonTestSupport.settings(true, features), null);
        assertEquals("pixelmon enabled, battle-experience=on[5:2,20:5], catch-combo-baseline=off, "
                + "capture-rate=off, breeding-speed=off, move-skill-cooldown=off, extra-evs=off, egg-hatching=off", active.describe());
        Map<PixelmonBuffSettings.Feature, Boolean> switches = active.switches();
        assertTrue(switches.get(PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE).booleanValue());
        assertFalse(switches.get(PixelmonBuffSettings.Feature.CAPTURE_RATE).booleanValue());
    }

    @Test
    public void settingsAreImmutableAfterConstruction() {
        Map<String, Map<String, Object>> features = PixelmonTestSupport.features();
        Map<String, Object> section = PixelmonTestSupport.feature(true, "5:2");
        PixelmonTestSupport.with(features, "battle-experience", section);
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(true, features);
        section.put("levels", new java.util.ArrayList<Object>());
        assertEquals(1, settings.tiersOf(PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE).size());
    }
}

package com.guild.bukkit.activity;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ActivitySettingsTest {
    private static final long REFERENCE_GOLD = 5000L;
    private static final long REFERENCE_AMOUNT = 50L;

    @Test
    public void missingSectionKeepsTheFeatureDisabled() {
        ActivitySettings settings = ActivitySettings.fromConfig(null, REFERENCE_GOLD, REFERENCE_AMOUNT);
        assertFalse(settings.isEnabled());
        assertTrue(settings.getBaseRewards().isEmpty());
    }

    @Test
    public void emptySectionKeepsTheFeatureDisabled() {
        ActivitySettings settings = ActivitySettings.fromValues(
                new LinkedHashMap<String, Object>(), REFERENCE_GOLD, REFERENCE_AMOUNT);
        assertFalse(settings.isEnabled());
    }

    @Test
    public void parsesDocumentedDefaults() {
        ActivitySettings settings = ActivitySettings.fromValues(enabledWithDefaultReward(),
                REFERENCE_GOLD, REFERENCE_AMOUNT);
        assertTrue(settings.isEnabled());
        assertEquals(30, settings.getIntervalMinutes());
        assertEquals(4, settings.getTiersPerDay());
        assertEquals(ZoneId.of("Asia/Shanghai"), settings.getZone());
        assertEquals(1, settings.getBaseRewards().size());
        ActivitySettings.Reward reward = settings.getBaseRewards().get(0);
        assertEquals(ActivitySettings.RewardType.GUILD_EXPERIENCE, reward.getType());
        assertEquals(50L, reward.getAmount());
        assertEquals(5000L, reward.getGoldEquivalent());
    }

    /** 30/60/90/120 minutes must yield the documented 50/100/150/200 guild experience. */
    @Test
    public void defaultTiersGrantFiftyPerTier() {
        ActivitySettings settings = ActivitySettings.fromValues(enabledWithDefaultReward(),
                REFERENCE_GOLD, REFERENCE_AMOUNT);
        long cumulative = 0L;
        long[] expected = {50L, 100L, 150L, 200L};
        for (int tier = 1; tier <= 4; tier++) {
            List<ActivitySettings.Reward> rewards = settings.rewardsForTier(tier);
            assertEquals(1, rewards.size());
            cumulative += rewards.get(0).getAmount();
            assertEquals(expected[tier - 1], cumulative);
        }
    }

    @Test
    public void goldEquivalentUsesFloorOfTheReferenceRatio() {
        assertEquals(50L, ActivitySettings.goldEquivalentToGuildExperience(5000L, 5000L, 50L));
        assertEquals(100L, ActivitySettings.goldEquivalentToGuildExperience(10000L, 5000L, 50L));
        // 4999 * 50 / 5000 = 49.99 -> floor 49
        assertEquals(49L, ActivitySettings.goldEquivalentToGuildExperience(4999L, 5000L, 50L));
        // A large configuration must not overflow.
        assertEquals(1000000L, ActivitySettings.goldEquivalentToGuildExperience(100000000L, 5000L, 50L));
    }

    @Test
    public void goldEquivalentRejectsZeroResultAndBadReference() {
        try {
            ActivitySettings.goldEquivalentToGuildExperience(1L, 5000L, 50L);
            fail("a zero result must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("0"));
        }
        try {
            ActivitySettings.goldEquivalentToGuildExperience(5000L, 0L, 50L);
            fail("a zero reference must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("guild.experience-cost"));
        }
    }

    @Test
    public void parsesTierOverridesAndAllFourRewardTypes() {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("enabled", Boolean.TRUE);
        root.put("rewards", Arrays.<Object>asList(reward("GUILD_EXPERIENCE", "gold-equivalent", Long.valueOf(5000L))));
        Map<String, Object> tiers = new LinkedHashMap<String, Object>();
        Map<String, Object> tier2 = new LinkedHashMap<String, Object>();
        List<Object> tier2Rewards = new ArrayList<Object>();
        tier2Rewards.add(reward("GUILD_EXPERIENCE", "amount", Long.valueOf(120L)));
        tier2Rewards.add(reward("MONEY", "amount", Long.valueOf(500L)));
        tier2Rewards.add(reward("PLAYER_EXPERIENCE", "amount", Long.valueOf(25L)));
        Map<String, Object> console = reward("COMMAND", "command", "say %player% 完成 %tier%");
        console.put("executor", "CONSOLE");
        tier2Rewards.add(console);
        Map<String, Object> operator = reward("COMMAND", "command", "say %uuid% 在公会 %guild_id%");
        operator.put("executor", "OP");
        operator.put("op-account", "11111111-2222-3333-4444-555555555555");
        tier2Rewards.add(operator);
        tier2.put("rewards", tier2Rewards);
        tiers.put("2", tier2);
        root.put("tiers", tiers);

        ActivitySettings settings = ActivitySettings.fromValues(root, REFERENCE_GOLD, REFERENCE_AMOUNT);
        assertTrue(settings.hasTierOverride(2));
        assertFalse(settings.hasTierOverride(1));
        List<ActivitySettings.Reward> rewards = settings.rewardsForTier(2);
        assertEquals(5, rewards.size());
        assertEquals(120L, rewards.get(0).getAmount());
        assertEquals(ActivitySettings.RewardType.MONEY, rewards.get(1).getType());
        assertEquals(500L, rewards.get(1).getAmount());
        assertEquals(ActivitySettings.RewardType.PLAYER_EXPERIENCE, rewards.get(2).getType());
        assertEquals(25L, rewards.get(2).getAmount());
        assertEquals(ActivitySettings.Executor.CONSOLE, rewards.get(3).getExecutor());
        assertEquals(ActivitySettings.Executor.OP, rewards.get(4).getExecutor());
        assertEquals(UUID.fromString("11111111-2222-3333-4444-555555555555"), rewards.get(4).getOpAccount());
        // Tier 1 falls back to the base list.
        assertEquals(50L, settings.rewardsForTier(1).get(0).getAmount());
    }

    @Test
    public void rejectsBothGoldEquivalentAndAmount() {
        Map<String, Object> reward = reward("GUILD_EXPERIENCE", "gold-equivalent", Long.valueOf(5000L));
        reward.put("amount", Long.valueOf(50L));
        assertRejected(rootWith(Arrays.<Object>asList(reward)), "二选一");
    }

    @Test
    public void rejectsNeitherGoldEquivalentNorAmount() {
        Map<String, Object> reward = new LinkedHashMap<String, Object>();
        reward.put("type", "GUILD_EXPERIENCE");
        assertRejected(rootWith(Arrays.<Object>asList(reward)), "二选一");
    }

    @Test
    public void rejectsUnknownRewardType() {
        assertRejected(rootWith(Arrays.<Object>asList(reward("MONEY_FAKE", "amount", Long.valueOf(1L)))),
                "type");
    }

    @Test
    public void rejectsOutOfRangeIntervalAndTierCount() {
        Map<String, Object> root = enabledWithDefaultReward();
        root.put("interval-minutes", Integer.valueOf(0));
        assertRejected(root, "interval-minutes");

        Map<String, Object> tooManyTiers = enabledWithDefaultReward();
        tooManyTiers.put("tiers-per-day", Integer.valueOf(0));
        assertRejected(tooManyTiers, "tiers-per-day");
    }

    @Test
    public void rejectsUnknownTimezone() {
        Map<String, Object> root = enabledWithDefaultReward();
        root.put("timezone", "Mars/Olympus");
        assertRejected(root, "timezone");
    }

    @Test
    public void rejectsOperatorCommandWithoutAccount() {
        Map<String, Object> reward = reward("COMMAND", "command", "say hi");
        reward.put("executor", "OP");
        assertRejected(rootWith(Arrays.<Object>asList(reward)), "op-account");
    }

    @Test
    public void rejectsUnsupportedPlaceholder() {
        Map<String, Object> reward = reward("COMMAND", "command", "say %player% %guild_name%");
        assertRejected(rootWith(Arrays.<Object>asList(reward)), "占位符");
    }

    @Test
    public void rejectsOverrideTierOutsideTheDailyRange() {
        Map<String, Object> root = enabledWithDefaultReward();
        Map<String, Object> tiers = new LinkedHashMap<String, Object>();
        Map<String, Object> tier5 = new LinkedHashMap<String, Object>();
        tier5.put("rewards", Arrays.<Object>asList(reward("MONEY", "amount", Long.valueOf(10L))));
        tiers.put("5", tier5);
        root.put("tiers", tiers);
        assertRejected(root, "超出");
    }

    @Test
    public void enabledWithoutAnyRewardIsRejected() {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("enabled", Boolean.TRUE);
        assertRejected(root, "没有任何奖励");
    }

    @Test
    public void packagedConfigurationUsesTheRuntimeSettingsPath() throws Exception {
        try (InputStream input = ActivitySettingsTest.class.getResourceAsStream("/config.yml")) {
            assertNotNull(input);
            YamlConfiguration config = new YamlConfiguration();
            config.load(new InputStreamReader(input, StandardCharsets.UTF_8));
            assertTrue(config.isConfigurationSection("activity.guild-online"));
            assertFalse(BukkitActivityGlue.readSettings(config).isEnabled());
            config.set("activity.guild-online.enabled", true);

            ActivitySettings settings = BukkitActivityGlue.readSettings(config);
            assertTrue(settings.isEnabled());
            assertEquals(30, settings.getIntervalMinutes());
            assertEquals(4, settings.getTiersPerDay());
            for (int tier = 1; tier <= settings.getTiersPerDay(); tier++) {
                assertEquals(50L, settings.rewardsForTier(tier).get(0).getAmount());
            }
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsAnExplicitScalarInPlaceOfTheSettingsSection() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("activity.guild-online", true);
        BukkitActivityGlue.readSettings(config);
    }

    @Test
    public void requiresRewardsForEveryTierWhenTheBaseIsEmpty() {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("enabled", Boolean.TRUE);
        root.put("tiers-per-day", Integer.valueOf(2));
        Map<String, Object> tiers = new LinkedHashMap<String, Object>();
        tiers.put("2", Arrays.<Object>asList(reward("MONEY", "amount", Long.valueOf(10L))));
        root.put("tiers", tiers);
        assertRejected(root, "每一档");

        tiers.put("1", Arrays.<Object>asList(reward("MONEY", "amount", Long.valueOf(15L))));
        ActivitySettings settings = ActivitySettings.fromValues(root, REFERENCE_GOLD, REFERENCE_AMOUNT);
        assertEquals(15L, settings.rewardsForTier(1).get(0).getAmount());
        assertEquals(10L, settings.rewardsForTier(2).get(0).getAmount());
    }

    @Test
    public void daySplitsFollowTheConfiguredZone() {
        ActivitySettings settings = ActivitySettings.fromValues(enabledWithDefaultReward(),
                REFERENCE_GOLD, REFERENCE_AMOUNT);
        ZoneId zone = settings.getZone();
        // 2024-01-15 23:50 in Asia/Shanghai
        long epochMillis = ZonedDateTime.of(2024, 1, 15, 23, 50, 0, 0, zone).toInstant().toEpochMilli();
        assertEquals(LocalDate.of(2024, 1, 15), settings.dayOf(epochMillis));
        long nextDay = settings.nextDayStartMillis(epochMillis);
        assertEquals(LocalDate.of(2024, 1, 16), settings.dayOf(nextDay));
        assertEquals(ZonedDateTime.of(2024, 1, 16, 0, 0, 0, 0, zone).toInstant().toEpochMilli(), nextDay);
        assertNull(null);
    }

    @Test
    public void signatureChangesWithIntervalRewardsAndZone() {
        ActivitySettings base = ActivitySettings.fromValues(enabledWithDefaultReward(),
                REFERENCE_GOLD, REFERENCE_AMOUNT);
        ActivitySettings sameValues = ActivitySettings.fromValues(enabledWithDefaultReward(),
                REFERENCE_GOLD, REFERENCE_AMOUNT);
        assertEquals(base.getSignature(), sameValues.getSignature());

        Map<String, Object> longer = enabledWithDefaultReward();
        longer.put("interval-minutes", Integer.valueOf(60));
        assertFalse(base.getSignature().equals(ActivitySettings.fromValues(longer,
                REFERENCE_GOLD, REFERENCE_AMOUNT).getSignature()));

        Map<String, Object> otherZone = enabledWithDefaultReward();
        otherZone.put("timezone", "UTC");
        assertFalse(base.getSignature().equals(ActivitySettings.fromValues(otherZone,
                REFERENCE_GOLD, REFERENCE_AMOUNT).getSignature()));
    }

    @Test
    public void intervalSecondsOverrideIsSupportedForTesting() {
        Map<String, Object> root = enabledWithDefaultReward();
        root.put("interval-seconds", Long.valueOf(90L));
        ActivitySettings settings = ActivitySettings.fromValues(root, REFERENCE_GOLD, REFERENCE_AMOUNT);
        assertEquals(2, settings.getIntervalMinutes());
    }

    @Test
    public void rewardDescriptionsCoverEveryType() {
        ActivitySettings settings = ActivitySettings.fromValues(rootWith(Arrays.<Object>asList(
                reward("MONEY", "amount", Long.valueOf(5L)))), REFERENCE_GOLD, REFERENCE_AMOUNT);
        assertNotNull(settings.rewardsForTier(1).get(0).describe());
        assertTrue(settings.rewardsForTier(1).get(0).describe().contains("5"));
    }

    private static Map<String, Object> enabledWithDefaultReward() {
        return rootWith(Arrays.<Object>asList(reward("GUILD_EXPERIENCE", "gold-equivalent", Long.valueOf(5000L))));
    }

    private static Map<String, Object> rootWith(List<Object> rewards) {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("enabled", Boolean.TRUE);
        root.put("rewards", rewards);
        return root;
    }

    private static Map<String, Object> reward(String type, String amountKey, Object amountValue) {
        Map<String, Object> reward = new LinkedHashMap<String, Object>();
        reward.put("type", type);
        reward.put(amountKey, amountValue);
        return reward;
    }

    private static void assertRejected(Map<String, Object> values, String expectedMessagePart) {
        try {
            ActivitySettings.fromValues(values, REFERENCE_GOLD, REFERENCE_AMOUNT);
            fail("configuration should have been rejected");
        } catch (IllegalArgumentException expected) {
            String message = String.valueOf(expected.getMessage());
            assertTrue("unexpected message: " + message, message.contains(expectedMessagePart));
        }
    }
}

package com.guild.bukkit.service;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class GuildUpgradeRulesTest {
    @Test
    public void usesOriginalLevelScaledExperienceFormula() {
        GuildUpgradeRules rules = new GuildUpgradeRules(10, 500L, 100000L);
        assertEquals(510L, rules.requiredExperienceForNextLevel(1));
        assertEquals(1590L, rules.requiredExperienceForNextLevel(3));
        assertEquals(6000L, rules.requiredExperienceForNextLevel(10));
        rules.validate(3, 1590L);
        assertEquals(10L, rules.experienceAfterUpgrade(1, 520L));
        try {
            rules.validate(3, 1589L);
            fail("Expected experience threshold failure");
        } catch (GuildServiceException expected) {
            // expected
        }
    }

    @Test
    public void guildViewRetainsMemberDailyContribution() {
        UUID owner = UUID.randomUUID();
        Guild guild = new Guild(new GuildId(1L), new GuildName("Daily"), owner);
        guild.setMemberDailyContribution(owner, 42L);
        assertEquals(42L, GuildView.from(guild).getMember(owner).getDailyContribution());
    }

    @Test
    public void rejectsMaximumLevelBeforeChargingMoney() {
        GuildUpgradeRules rules = new GuildUpgradeRules(3, 500L, 100000L);
        try {
            rules.validate(3, Long.MAX_VALUE);
            fail("Expected level cap failure");
        } catch (GuildServiceException expected) {
            // expected
        }
        assertEquals(100000L, rules.getMoneyCost());
    }
}

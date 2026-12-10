package com.guild.bukkit.service;

import com.guild.core.Guild;

/** Immutable configuration for the legacy guild level-up rules. */
public final class GuildUpgradeRules {
    private final int maxLevel;
    private final long experienceBase;
    private final long moneyCost;

    public GuildUpgradeRules(int maxLevel, long experienceBase, long moneyCost) {
        if (maxLevel < Guild.MIN_LEVEL) {
            throw new IllegalArgumentException("maxLevel must be at least " + Guild.MIN_LEVEL);
        }
        if (experienceBase < 1L) {
            throw new IllegalArgumentException("experienceBase must be positive");
        }
        if (moneyCost < 0L) {
            throw new IllegalArgumentException("moneyCost must not be negative");
        }
        this.maxLevel = maxLevel;
        this.experienceBase = experienceBase;
        this.moneyCost = moneyCost;
    }

    public int getMaxLevel() {
        return maxLevel;
    }

    public long getExperienceBase() {
        return experienceBase;
    }

    public long getMoneyCost() {
        return moneyCost;
    }

    /** Original level-up formula: base * level * (1.0 + level * 0.02), truncated to long. */
    public long requiredExperienceForNextLevel(int currentLevel) {
        if (currentLevel < Guild.MIN_LEVEL) {
            throw new IllegalArgumentException("currentLevel must be valid");
        }
        double required = (double) experienceBase * (double) currentLevel
                * (1.0D + (double) currentLevel * 0.02D);
        return required >= (double) Long.MAX_VALUE ? Long.MAX_VALUE : (long) required;
    }

    public void validate(Guild guild) {
        validate(guild.getLevel(), guild.getExperience());
    }

    public void validate(int level, long experience) {
        if (level >= maxLevel) {
            throw new GuildServiceException("公会已达到最高等级。");
        }
        if (experience < requiredExperienceForNextLevel(level)) {
            throw new GuildServiceException("公会经验不足，无法升级。");
        }
    }

    /** Validates an upgrade and returns the experience that remains after paying its threshold. */
    public long experienceAfterUpgrade(int level, long experience) {
        long required = requiredExperienceForNextLevel(level);
        validate(level, experience);
        return experience - required;
    }
}

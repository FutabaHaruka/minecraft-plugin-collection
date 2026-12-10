package com.guild.bukkit.listener;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/** Immutable, bounded values for synchronous experience event listeners. */
final class ExperienceSettings {
    private final long playerKill;
    private final long monsterKill;
    private final long blockBreak;
    private final long blockPlace;

    private ExperienceSettings(long playerKill, long monsterKill, long blockBreak, long blockPlace) {
        this.playerKill = playerKill;
        this.monsterKill = monsterKill;
        this.blockBreak = blockBreak;
        this.blockPlace = blockPlace;
    }

    static ExperienceSettings from(FileConfiguration config) {
        if (config == null) {
            throw new NullPointerException("config");
        }
        ConfigurationSection section = config.getConfigurationSection("experience");
        if (section == null) {
            return new ExperienceSettings(0L, 0L, 0L, 0L);
        }
        return new ExperienceSettings(
                nonNegative(section.getLong("player-kill", 10L)),
                nonNegative(section.getLong("monster-kill", 5L)),
                nonNegative(section.getLong("block-break", 1L)),
                nonNegative(section.getLong("block-place", 1L)));
    }

    long getPlayerKill() {
        return playerKill;
    }

    long getMonsterKill() {
        return monsterKill;
    }

    long getBlockBreak() {
        return blockBreak;
    }

    long getBlockPlace() {
        return blockPlace;
    }

    private static long nonNegative(long value) {
        return Math.max(0L, value);
    }
}

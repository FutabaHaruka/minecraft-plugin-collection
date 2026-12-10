package com.guild.bukkit.service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Main-thread accumulator for high-frequency experience events. It deliberately
 * stores a guild ID rather than a display name, so a rename cannot redirect a
 * pending contribution to another guild.
 */
final class ExperienceContributionBatch {
    private final long guildId;
    private final LinkedHashMap<UUID, Long> contributions = new LinkedHashMap<UUID, Long>();
    private long totalExperience;

    ExperienceContributionBatch(long guildId) {
        if (guildId <= 0L) {
            throw new IllegalArgumentException("guildId must be positive");
        }
        this.guildId = guildId;
    }

    long getGuildId() {
        return guildId;
    }

    long getTotalExperience() {
        return totalExperience;
    }

    boolean isEmpty() {
        return totalExperience == 0L;
    }

    Map<UUID, Long> getContributions() {
        return Collections.unmodifiableMap(new LinkedHashMap<UUID, Long>(contributions));
    }

    void add(UUID playerId, long amount) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        if (amount <= 0L) {
            throw new IllegalArgumentException("amount must be positive");
        }
        long previous = contributions.containsKey(playerId) ? contributions.get(playerId).longValue() : 0L;
        long updated = safeAdd(previous, amount);
        totalExperience = safeAdd(totalExperience, amount);
        contributions.put(playerId, Long.valueOf(updated));
    }

    void merge(ExperienceContributionBatch other) {
        if (other == null) {
            throw new NullPointerException("other");
        }
        if (guildId != other.guildId) {
            throw new IllegalArgumentException("Cannot merge batches for different guilds");
        }
        for (Map.Entry<UUID, Long> entry : other.contributions.entrySet()) {
            add(entry.getKey(), entry.getValue().longValue());
        }
    }

    private static long safeAdd(long first, long second) {
        if (second > Long.MAX_VALUE - first) {
            throw new IllegalArgumentException("experience increment overflows long");
        }
        return first + second;
    }
}

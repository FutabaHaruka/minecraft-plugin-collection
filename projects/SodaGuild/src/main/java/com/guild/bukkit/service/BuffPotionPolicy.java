package com.guild.bukkit.service;

/**
 * Decides whether a configured potion may be applied over an effect the player already has.
 * A guild buff must never weaken or shorten an effect whose origin this plugin cannot prove, so
 * stronger amplifiers and longer remaining durations are left untouched and simply expire.
 */
final class BuffPotionPolicy {
    private BuffPotionPolicy() {
    }

    static boolean shouldApply(int amplifier, int durationTicks, int existingAmplifier, int existingDurationTicks) {
        if (existingAmplifier > amplifier) {
            return false;
        }
        return existingAmplifier != amplifier || existingDurationTicks <= durationTicks;
    }
}

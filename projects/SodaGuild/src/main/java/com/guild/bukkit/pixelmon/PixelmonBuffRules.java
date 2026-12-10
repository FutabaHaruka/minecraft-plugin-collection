package com.guild.bukkit.pixelmon;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.ToIntFunction;

/**
 * Pure gameplay rules for the optional Pixelmon section.
 *
 * <p>Nothing here touches Bukkit, Forge or Pixelmon, so the maths and every guard can be
 * unit tested without a server. The bridge only resolves native values and hands them to
 * this class.</p>
 */
public final class PixelmonBuffRules {

    /** Pixelmon clamps experience at Integer.MAX_VALUE; an int overflow would turn into a loss. */
    private static final long MAX_EXPERIENCE = Integer.MAX_VALUE;

    private final PixelmonBuffSettings settings;
    private final ToIntFunction<UUID> guildLevel;

    public PixelmonBuffRules(PixelmonBuffSettings settings, ToIntFunction<UUID> guildLevel) {
        if (settings == null) throw new NullPointerException("settings");
        this.settings = settings;
        this.guildLevel = guildLevel;
    }

    public PixelmonBuffSettings getSettings() { return settings; }

    /** Guild level of an online player, or zero when there is no guild, member row or lookup. */
    public int guildLevelOf(UUID playerId) {
        if (playerId == null || guildLevel == null) return 0;
        try {
            int level = guildLevel.applyAsInt(playerId);
            return level > 0 ? level : 0;
        } catch (Throwable error) {
            return 0;
        }
    }

    /** Bonus percent from the guild's level for a percent based feature. */
    public int percentFor(PixelmonBuffSettings.Feature feature, UUID playerId) {
        return settings.valueFor(feature, guildLevelOf(playerId));
    }

    /**
     * Battle experience after the guild bonus.
     *
     * @param baseExperience experience Pixelmon awarded before the bonus
     * @param playerId       owner of the receiving Pokemon, or null when unknown
     * @return the boosted value, or {@code baseExperience} unchanged when nothing applies
     */
    public int applyBattleExperience(int baseExperience, UUID playerId) {
        if (baseExperience <= 0 || playerId == null) return baseExperience;
        int percent = percentFor(PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE, playerId);
        if (percent <= 0) return baseExperience;
        long boosted = (long) baseExperience * (100L + percent) / 100L;
        long clamped = Math.min(boosted, MAX_EXPERIENCE);
        return (int) clamped;
    }

    /**
     * Number of a new capture combo count that the guild bonus credits. Only the first
     * capture of a chain (native count exactly 1) is affected, so a chain that already
     * carries its bonus is never increased twice.
     */
    public int comboCountAfterCapture(int nativeCount, UUID playerId) {
        if (nativeCount != 1 || playerId == null) return nativeCount;
        int bonus = percentFor(PixelmonBuffSettings.Feature.CATCH_COMBO_BASELINE, playerId);
        if (bonus <= 0) return nativeCount;
        return nativeCount + bonus;
    }

    /**
     * Ball bonus after the guild bonus.
     *
     * <p>Pixelmon's {@code CaptureEvent.StartCapture#getBallBonus()} is the multiplier applied
     * on top of the catch rate (the same field raid captures expose), not a value normalised
     * to one, so the guild bonus is a multiplicative increase. Non-positive or non-finite
     * native values are left untouched instead of being guessed at.</p>
     *
     * @param ballBonus native multiplier
     * @param playerId  capturing player, or null when unknown
     */
    public double applyCaptureRate(double ballBonus, UUID playerId) {
        if (!(ballBonus > 0D) || Double.isInfinite(ballBonus) || playerId == null) return ballBonus;
        int percent = percentFor(PixelmonBuffSettings.Feature.CAPTURE_RATE, playerId);
        if (percent <= 0) return ballBonus;
        double boosted = ballBonus * (1D + percent / 100D);
        return Double.isInfinite(boosted) ? ballBonus : boosted;
    }

    /** BreedingTicks is the required delay, which the ranch divides by environmental strength. */
    public int applyBreedingDelay(int ticks, UUID playerId) {
        return shorten(ticks, percentFor(PixelmonBuffSettings.Feature.BREEDING_SPEED, playerId));
    }

    /**
     * Move skill cooldown after the guild bonus. A shortened cooldown never drops below one
     * tick, so a free instant recast is impossible.
     *
     * @param cooldownTicks positive cooldown reported by the event
     * @param playerId      owning player, or null when unknown
     */
    public int applyMoveSkillCooldown(int cooldownTicks, UUID playerId) {
        return shorten(cooldownTicks, percentFor(PixelmonBuffSettings.Feature.MOVE_SKILL_COOLDOWN, playerId));
    }

    private static int shorten(int ticks, int percent) {
        if (ticks <= 0 || percent <= 0) return ticks;
        // Round the reduction down to respect the configured percentage on short timers.
        return ticks - (int) ((long) ticks * percent / 100L);
    }

    /** Diagnostics summary used by the one-time status log. */
    public String describe() {
        if (!settings.isEnabled()) return "pixelmon section disabled";
        StringBuilder text = new StringBuilder("pixelmon enabled");
        for (PixelmonBuffSettings.Feature feature : PixelmonBuffSettings.Feature.values()) {
            text.append(", ").append(feature.key()).append('=')
                    .append(settings.isFeatureEnabled(feature) ? "on" : "off");
            List<PixelmonBuffSettings.Tier> tiers = settings.tiersOf(feature);
            if (!tiers.isEmpty()) {
                text.append('[');
                for (int index = 0; index < tiers.size(); index++) {
                    if (index > 0) text.append(',');
                    text.append(tiers.get(index));
                }
                text.append(']');
            }
        }
        return text.toString();
    }

    /** Feature switch snapshot for the status output, ordered by enum declaration. */
    public Map<PixelmonBuffSettings.Feature, Boolean> switches() {
        Map<PixelmonBuffSettings.Feature, Boolean> result =
                new EnumMap<PixelmonBuffSettings.Feature, Boolean>(PixelmonBuffSettings.Feature.class);
        for (PixelmonBuffSettings.Feature feature : PixelmonBuffSettings.Feature.values()) {
            result.put(feature, Boolean.valueOf(settings.isFeatureEnabled(feature)));
        }
        return result;
    }
}

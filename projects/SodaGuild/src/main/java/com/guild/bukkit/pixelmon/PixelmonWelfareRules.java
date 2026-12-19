package com.guild.bukkit.pixelmon;

/**
 * Pure integer arithmetic for the optional Pixelmon welfare hooks.
 *
 * <p>Both hooks were checked against their real dispatch sites in Pixelmon 1.12.2-8.4.2:</p>
 *
 * <ul>
 *   <li>{@code EVStore.gainEV} posts {@code EVsGainedEvent} <em>before</em> the per stat
 *       assignment and before the native {@code MAX_EVS} (252 per stat) and
 *       {@code MAX_TOTAL_EVS} (510) clamp, and the mutable {@code evs} array is a copy that
 *       is written back with {@code fillFromArray} and clamped afterwards. Growing it here
 *       can therefore never break either cap, and the vitamin, wing and feather sources use
 *       the {@code EVsGainedEvent$Item} subclass, which the handler ignores.</li>
 *   <li>{@code TileEntityRanchBlock.claimEgg} posts {@code BreedEvent$CollectEgg} before the
 *       egg enters the party and stores {@code event.getEgg()}, so changing that egg's cycles
 *       travels with the egg. {@code Pokemon.setEggCycles} nulls the value and hatches
 *       instantly when it is negative, so this class never returns a value below one.</li>
 * </ul>
 *
 * <p>Nothing here touches Bukkit, Forge or Pixelmon, so every guard can be unit tested
 * without a server. Percentages are always clamped to a small hard cap, no method can make
 * a value worse for the player, and no experience, item, money, drop, shiny, IV, legendary
 * or PvP value is produced anywhere in this class.</p>
 */
public final class PixelmonWelfareRules {

    /** EV array order of {@code EVStore.getArray()}: hp, attack, defence, sp.atk, sp.def, speed. */
    public static final int EV_SLOTS = 6;

    /** Fixed point denominator for every "percent" value in this class. */
    public static final int PERCENT_BASE = 100;

    /** Hard cap for the extra EV feature, matching the small caps of the other Pixelmon buffs. */
    public static final int EXTRA_EVS_CAP_PERCENT = 5;

    /** Hard cap for the egg cycle feature. */
    public static final int EGG_CYCLES_CAP_PERCENT = 5;

    /** At most one extra EV per gain, so a single event can never be farmed. */
    public static final int MAX_EXTRA_EVS_PER_GAIN = 1;

    /** Upper bound of the fractional carry, so the accumulator cannot grow without limit. */
    public static final long MAX_EV_CARRY = PERCENT_BASE * MAX_EXTRA_EVS_PER_GAIN + (PERCENT_BASE - 1);

    /** An egg always keeps at least one cycle so it can still hatch through normal play. */
    public static final int MIN_EGG_CYCLES = 1;

    /**
     * Upper bound of the egg cycle fractional carry: the carry is the exact remainder in
     * percent units, so it is always in {@code 0..99} and the accumulator cannot grow
     * without limit.
     */
    public static final long MAX_EGG_CARRY = PERCENT_BASE - 1;

    private PixelmonWelfareRules() {
    }

    /** Clamps a configured percent to its feature cap; anything unusable becomes zero. */
    public static int clampPercent(int percent, int cap) {
        if (percent <= 0 || cap <= 0) return 0;
        return Math.min(percent, cap);
    }

    /**
     * Result of one EV gain event: the extra EVs per slot plus the carry to keep for the
     * next event of the same Pokemon.
     */
    public static final class EvBonus {

        private static final EvBonus NONE = new EvBonus(new int[EV_SLOTS], 0L);

        private final int[] extra;
        private final long carry;

        private EvBonus(int[] extra, long carry) {
            this.extra = extra;
            this.carry = carry;
        }

        /** Extra EVs to add to each slot, in {@code EVStore.getArray()} order. */
        public int[] extra() {
            return extra.clone();
        }

        /** Extra EVs for one slot, in {@code EVStore.getArray()} order. */
        public int extraAt(int slot) {
            if (slot < 0 || slot >= EV_SLOTS) return 0;
            return extra[slot];
        }

        /** Fractional carry handed to the next gain of the same Pokemon, in percent units. */
        public long carry() {
            return carry;
        }

        /** True when this event actually grants something. */
        public boolean hasBonus() {
            for (int value : extra) {
                if (value > 0) return true;
            }
            return false;
        }
    }

    /**
     * Extra EVs for one battle gain.
     *
     * <p>A single fight yields only one to three EVs, so a plain percentage would always
     * truncate to zero. The remainder is therefore carried in percent units: with
     * {@code percent = 5} and a base total of one EV, every twentieth gain adds exactly one
     * EV, which is the same long run value as a real five percent increase, without the
     * "always round up to one" that would double a single fight's yield.</p>
     *
     * @param baseEvs native EV gain as read from {@code EVsGainedEvent.evs}
     * @param percent configured percent, clamped to {@link #EXTRA_EVS_CAP_PERCENT}
     * @param carry   carry from the previous gain, normally {@code 0}
     * @return the extra EVs, at most {@link #MAX_EXTRA_EVS_PER_GAIN} in one slot
     */
    public static EvBonus extraEvs(int[] baseEvs, int percent, long carry) {
        long boundedCarry = normalizeCarry(carry);
        int cappedPercent = clampPercent(percent, EXTRA_EVS_CAP_PERCENT);
        if (baseEvs == null || baseEvs.length != EV_SLOTS || cappedPercent <= 0) {
            return unchanged(boundedCarry);
        }
        int total = 0;
        int largestSlot = -1;
        int largestValue = 0;
        for (int slot = 0; slot < EV_SLOTS; slot++) {
            int value = baseEvs[slot];
            if (value <= 0) continue;
            total += value;
            if (value > largestValue) {
                largestValue = value;
                largestSlot = slot;
            }
        }
        if (total <= 0 || largestSlot < 0) return unchanged(boundedCarry);

        long numerator = boundedCarry + (long) total * cappedPercent;
        long granted = numerator / PERCENT_BASE;
        if (granted <= 0) return unchanged(numerator);
        if (granted > MAX_EXTRA_EVS_PER_GAIN) {
            granted = MAX_EXTRA_EVS_PER_GAIN;
        }
        long nextCarry = normalizeCarry(numerator - granted * PERCENT_BASE);
        int[] extra = new int[EV_SLOTS];
        extra[largestSlot] = (int) granted;
        return new EvBonus(extra, nextCarry);
    }

    private static EvBonus unchanged(long carry) {
        if (carry == 0L) return EvBonus.NONE;
        return new EvBonus(new int[EV_SLOTS], carry);
    }

    private static long normalizeCarry(long carry) {
        if (carry <= 0L) return 0L;
        if (carry > MAX_EV_CARRY) return MAX_EV_CARRY;
        return carry;
    }

    /**
     * Result of one egg hatching event: the egg cycles after the bonus plus the carry to
     * keep for the next egg of the same player.
     */
    public static final class EggBonus {

        private final int naturalCycles;
        private final int cycles;
        private final long carry;

        EggBonus(int naturalCycles, int cycles, long carry) {
            this.naturalCycles = naturalCycles;
            this.cycles = cycles;
            this.carry = carry;
        }

        /** Egg cycles the egg would have had without the bonus. */
        public int nativeCycles() {
            return naturalCycles;
        }

        /** Egg cycles the egg should have after the bonus, never below {@link #MIN_EGG_CYCLES}. */
        public int cycles() {
            return cycles;
        }

        /** Fractional carry handed to the next egg of the same player, in percent units. */
        public long carry() {
            return carry;
        }

        /** True when this egg is actually shortened. */
        public boolean hasBonus() {
            return cycles < naturalCycles;
        }
    }

    /**
     * Egg cycles after the bonus, with the fractional remainder carried to the next egg of
     * the same player.
     *
     * <p>A plain percentage truncates: with {@code percent = 5} an egg of five cycles
     * loses 0.25 of a cycle, which truncates to nothing every single time. The remainder is
     * therefore carried in percent units as {@code numerator % 100} in {@code 0..99}: with
     * five cycles at five percent the carry after each egg is 25, 50, 75, then 0 with one
     * cycle lost on every fourth egg, so twenty eggs lose exactly five cycles. Long run
     * this is the same value as a real five percent reduction, without ever rounding a
     * partial cycle up. The carry is bounded by {@link #MAX_EGG_CARRY}, and an egg is never
     * shortened below {@link #MIN_EGG_CYCLES}: an egg with one cycle left, or with no cycle
     * data at all, is left untouched. {@code Pokemon.setEggCycles} treats a negative cycle
     * count as "hatch now", which is exactly what this method must never trigger.</p>
     *
     * @param nativeCycles cycles the egg would have without the bonus
     * @param percent      configured percent, clamped to {@link #EGG_CYCLES_CAP_PERCENT}
     * @param carry        carry from the previous egg of the same player, normally {@code 0}
     * @return the cycles after the bonus and the carry for the next egg
     */
    public static EggBonus eggCyclesWithCarry(int nativeCycles, int percent, long carry) {
        long boundedCarry = normalizeEggCarry(carry);
        int cappedPercent = clampPercent(percent, EGG_CYCLES_CAP_PERCENT);
        if (nativeCycles <= MIN_EGG_CYCLES || cappedPercent <= 0) {
            // Nothing can be taken from this egg; the remainder stays as it was.
            return new EggBonus(nativeCycles, nativeCycles, boundedCarry);
        }
        long numerator = boundedCarry + (long) nativeCycles * cappedPercent;
        long reduction = numerator / PERCENT_BASE;
        long nextCarry = numerator % PERCENT_BASE;
        if (reduction <= 0L) {
            // Less than one whole cycle owed yet: the remainder waits for the next egg.
            return new EggBonus(nativeCycles, nativeCycles, normalizeEggCarry(nextCarry));
        }
        int floor = nativeCycles - (int) reduction;
        if (floor < MIN_EGG_CYCLES) {
            floor = MIN_EGG_CYCLES;
            // The reduction was clipped at the one cycle floor; only the applied part is
            // charged against the owed total, the rest waits as bounded carry.
            nextCarry = normalizeEggCarry(numerator - (long) (nativeCycles - MIN_EGG_CYCLES) * PERCENT_BASE);
        } else {
            // Exactly one whole percent unit per applied reduction: the numerator % 100
            // remainder is the new carry (always in 0..99, the bound above).
            nextCarry = normalizeEggCarry(nextCarry);
        }
        return new EggBonus(nativeCycles, floor, nextCarry);
    }

    private static long normalizeEggCarry(long carry) {
        if (carry <= 0L) return 0L;
        if (carry > MAX_EGG_CARRY) return MAX_EGG_CARRY;
        return carry;
    }

    /**
     * Egg cycles after the bonus for a single egg with no history.
     *
     * <p>Only ever shortens an egg the player already earned and never below
     * {@link #MIN_EGG_CYCLES}. A remainder below one cycle only shows up over many eggs,
     * so use {@link #eggCyclesWithCarry(int, int, long)} for eggs that belong to a player.</p>
     */
    public static int eggCyclesAfterBonus(int nativeCycles, int percent) {
        return eggCyclesWithCarry(nativeCycles, percent, 0L).cycles();
    }
}

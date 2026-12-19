package com.guild.bukkit.pixelmon;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Guards the pure arithmetic of the optional Pixelmon welfare hooks.
 *
 * <p>Every case here is a value the native code of Pixelmon 8.4.2 will actually receive, so
 * a failure means a real gameplay change, not a stylistic one.</p>
 */
public class PixelmonWelfareRulesTest {

    private static int[] evs(int... values) {
        return values;
    }

    private static int[] oneEvIn(int slot) {
        int[] array = new int[PixelmonWelfareRules.EV_SLOTS];
        array[slot] = 1;
        return array;
    }

    // ---------------------------------------------------------------- extra EVs

    @Test
    public void extraEvsStaysSilentWhenTheFeatureIsOff() {
        PixelmonWelfareRules.EvBonus bonus = PixelmonWelfareRules.extraEvs(oneEvIn(0), 0, 0L);
        assertFalse(bonus.hasBonus());
        assertEquals(0L, bonus.carry());
        for (int slot = 0; slot < PixelmonWelfareRules.EV_SLOTS; slot++) {
            assertEquals(0, bonus.extraAt(slot));
        }
    }

    @Test
    public void extraEvsRejectsUnknownShapesInsteadOfGuessing() {
        assertFalse(PixelmonWelfareRules.extraEvs(null, 5, 0L).hasBonus());
        assertEquals(0L, PixelmonWelfareRules.extraEvs(null, 5, 0L).carry());
        assertFalse(PixelmonWelfareRules.extraEvs(evs(1, 2, 3), 5, 0L).hasBonus());
        assertFalse(PixelmonWelfareRules.extraEvs(new int[PixelmonWelfareRules.EV_SLOTS], 5, 0L).hasBonus());
    }

    @Test
    public void extraEvsCarriesTheFractionInsteadOfRoundingUp() {
        // A single fight is worth one EV; five percent of one must never become a whole EV.
        long carry = 0L;
        for (int gain = 1; gain <= 19; gain++) {
            PixelmonWelfareRules.EvBonus bonus = PixelmonWelfareRules.extraEvs(oneEvIn(3), 5, carry);
            assertFalse("gain " + gain + " must not grant an EV", bonus.hasBonus());
            carry = bonus.carry();
        }
        assertEquals(95L, carry);
        PixelmonWelfareRules.EvBonus twentieth = PixelmonWelfareRules.extraEvs(oneEvIn(3), 5, carry);
        assertTrue(twentieth.hasBonus());
        assertEquals(1, twentieth.extraAt(3));
        assertEquals(0L, twentieth.carry());
    }

    @Test
    public void extraEvsPaysOutExactlyTheConfiguredPercentOverManyFights() {
        long carry = 0L;
        int granted = 0;
        for (int gain = 0; gain < 100; gain++) {
            PixelmonWelfareRules.EvBonus bonus = PixelmonWelfareRules.extraEvs(oneEvIn(1), 5, carry);
            carry = bonus.carry();
            for (int slot = 0; slot < PixelmonWelfareRules.EV_SLOTS; slot++) {
                granted += bonus.extraAt(slot);
            }
        }
        assertEquals("100 single-EV fights at five percent are five EVs", 5, granted);
        assertEquals(0L, carry);
    }

    @Test
    public void extraEvsUsesTheLargestSlotAndBreaksTiesByOrder() {
        PixelmonWelfareRules.EvBonus bonus = PixelmonWelfareRules.extraEvs(evs(0, 2, 2, 0, 0, 1), 5, 99L);
        // 99 + (5 * 5) = 124 -> one EV granted, 24 carried, to the first of the two equal slots.
        assertTrue(bonus.hasBonus());
        assertEquals(1, bonus.extraAt(1));
        assertEquals(0, bonus.extraAt(2));
        assertEquals(24L, bonus.carry());
    }

    @Test
    public void extraEvsNeverGrantsMoreThanOneEvPerFight() {
        int[] hugeGain = evs(200, 0, 0, 0, 0, 0);
        PixelmonWelfareRules.EvBonus bonus = PixelmonWelfareRules.extraEvs(hugeGain, 5, 0L);
        assertEquals(1, bonus.extraAt(0));
        for (int slot = 1; slot < PixelmonWelfareRules.EV_SLOTS; slot++) {
            assertEquals(0, bonus.extraAt(slot));
        }
        assertTrue("carry must stay bounded", bonus.carry() <= PixelmonWelfareRules.MAX_EV_CARRY);
    }

    @Test
    public void extraEvsClampsAnOversizedCarry() {
        PixelmonWelfareRules.EvBonus bonus = PixelmonWelfareRules.extraEvs(oneEvIn(0), 5, 10_000L);
        assertTrue(bonus.carry() <= PixelmonWelfareRules.MAX_EV_CARRY);
        assertTrue(PixelmonWelfareRules.extraEvs(oneEvIn(0), 0, 10_000L).carry()
                <= PixelmonWelfareRules.MAX_EV_CARRY);
    }

    @Test
    public void extraEvsIgnoresNegativeGains() {
        assertFalse(PixelmonWelfareRules.extraEvs(evs(-5, 0, 0, 0, 0, 0), 5, 50L).hasBonus());
        PixelmonWelfareRules.EvBonus bonus = PixelmonWelfareRules.extraEvs(evs(-5, 1, 0, 0, 0, 0), 5, 99L);
        assertEquals("only the positive slot counts", 1, bonus.extraAt(1));
        assertEquals(4L, bonus.carry());
    }

    @Test
    public void extraEvsClampsTheConfiguredPercent() {
        // 50 percent would be a doubling; the cap of five percent must win.
        long carry = 0L;
        int granted = 0;
        for (int gain = 0; gain < 20; gain++) {
            PixelmonWelfareRules.EvBonus bonus = PixelmonWelfareRules.extraEvs(oneEvIn(0), 50, carry);
            carry = bonus.carry();
            granted += bonus.extraAt(0);
        }
        assertEquals(1, granted);
        assertEquals(PixelmonWelfareRules.EXTRA_EVS_CAP_PERCENT, PixelmonWelfareRules.clampPercent(50, 5));
    }

    // ---------------------------------------------------------------- egg cycles

    @Test
    public void eggCyclesAreReducedByTheClampedPercent() {
        assertEquals(19, PixelmonWelfareRules.eggCyclesAfterBonus(20, 5));
        assertEquals(95, PixelmonWelfareRules.eggCyclesAfterBonus(100, 5));
        assertEquals("an oversized percent is clamped to five", 95, PixelmonWelfareRules.eggCyclesAfterBonus(100, 80));
    }

    @Test
    public void eggCyclesNeverDropBelowOne() {
        assertEquals(1, PixelmonWelfareRules.eggCyclesAfterBonus(1, 5));
        assertEquals("a single remaining cycle is left alone", 1, PixelmonWelfareRules.eggCyclesAfterBonus(1, 20));
        assertEquals("zero cycle data is left alone", 0, PixelmonWelfareRules.eggCyclesAfterBonus(0, 100));
        assertEquals("a negative value must never be turned into a usable one",
                -2, PixelmonWelfareRules.eggCyclesAfterBonus(-2, 20));
    }

    @Test
    public void eggCyclesAreUnchangedWhenNothingApplies() {
        assertEquals("a remainder below one cycle does not shorten anything",
                5, PixelmonWelfareRules.eggCyclesAfterBonus(5, 5));
        assertEquals(20, PixelmonWelfareRules.eggCyclesAfterBonus(20, 0));
        assertEquals(20, PixelmonWelfareRules.eggCyclesAfterBonus(20, -10));
    }

    @Test
    public void eggCycleResultsAreAlwaysPositiveAndNeverLarger() {
        for (int cycles = -5; cycles <= 200; cycles++) {
            int result = PixelmonWelfareRules.eggCyclesAfterBonus(cycles, PixelmonWelfareRules.EGG_CYCLES_CAP_PERCENT);
            if (cycles <= PixelmonWelfareRules.MIN_EGG_CYCLES) {
                assertEquals("cycles " + cycles + " must be untouched", cycles, result);
            } else {
                assertTrue("cycles " + cycles + " reduced too far: " + result,
                        result >= PixelmonWelfareRules.MIN_EGG_CYCLES);
                assertTrue("cycles " + cycles + " grew: " + result, result <= cycles);
            }
        }
    }

    @Test
    public void eggCyclesCarryTheFractionSoSmallPercentsStillPayOut() {
        // Five cycles at five percent is a quarter of a cycle per egg: the carry runs
        // 25, 50, 75, 0 and every fourth egg loses one cycle. 20 eggs lose exactly 5.
        long carry = 0L;
        int totalReduction = 0;
        int shortened = 0;
        for (int egg = 1; egg <= 20; egg++) {
            PixelmonWelfareRules.EggBonus bonus = PixelmonWelfareRules.eggCyclesWithCarry(5, 5, carry);
            carry = bonus.carry();
            totalReduction += 5 - bonus.cycles();
            if (bonus.hasBonus()) shortened++;
            assertTrue("carry stays in 0..99", carry >= 0L && carry <= PixelmonWelfareRules.MAX_EGG_CARRY);
        }
        assertEquals("twenty five-cycle eggs at five percent lose five cycles", 5, totalReduction);
        assertEquals("five of twenty eggs are shortened", 5, shortened);
        assertEquals(0L, carry);
    }

    @Test
    public void eggCyclesFollowTheExpectedSequenceForAnOddPercent() {
        // Twenty cycles at two percent: 20,20,19,20,19,20 - the reported real-world case.
        long carry = 0L;
        int[] expected = {20, 20, 19, 20, 19, 20};
        for (int index = 0; index < expected.length; index++) {
            PixelmonWelfareRules.EggBonus bonus = PixelmonWelfareRules.eggCyclesWithCarry(20, 2, carry);
            assertEquals("egg " + (index + 1), expected[index], bonus.cycles());
            carry = bonus.carry();
        }
    }

    @Test
    public void eggCyclesNeverRoundUpARemainderBelowOneCycle() {
        // A single egg of five cycles at five percent has no whole cycle to lose yet.
        PixelmonWelfareRules.EggBonus first = PixelmonWelfareRules.eggCyclesWithCarry(5, 5, 0L);
        assertFalse(first.hasBonus());
        assertEquals(5, first.cycles());
        assertEquals(25L, first.carry());
        long carry = first.carry();
        // The fourth egg is the first one that loses a cycle: 25, 50, 75, 100 -> 0.
        for (int egg = 2; egg <= 3; egg++) {
            PixelmonWelfareRules.EggBonus quiet = PixelmonWelfareRules.eggCyclesWithCarry(5, 5, carry);
            assertFalse("egg " + egg + " must not be shortened", quiet.hasBonus());
            carry = quiet.carry();
        }
        assertEquals(75L, carry);
        PixelmonWelfareRules.EggBonus fourth = PixelmonWelfareRules.eggCyclesWithCarry(5, 5, carry);
        assertTrue(fourth.hasBonus());
        assertEquals(4, fourth.cycles());
        assertEquals(0L, fourth.carry());
    }

    @Test
    public void eggCyclesKeepTheAtLeastOneCycleFloorAndPayTheExpectedTotal() {
        // Two cycles at five percent is 0.1 cycle per egg: every tenth egg loses one
        // cycle and lands on the floor, the rest stay at two. No egg ever goes below one.
        long carry = 0L;
        int totalReduction = 0;
        for (int egg = 1; egg <= 100; egg++) {
            PixelmonWelfareRules.EggBonus bonus = PixelmonWelfareRules.eggCyclesWithCarry(2, 5, carry);
            carry = bonus.carry();
            assertTrue("egg " + egg + " must stay at one or two cycles",
                    bonus.cycles() >= PixelmonWelfareRules.MIN_EGG_CYCLES && bonus.cycles() <= 2);
            totalReduction += 2 - bonus.cycles();
            assertTrue("carry stays bounded, egg " + egg,
                    carry >= 0L && carry <= PixelmonWelfareRules.MAX_EGG_CARRY);
        }
        // 100 two-cycle eggs at five percent owe 10 cycles of reduction: exactly one
        // cycle off every tenth egg, never clipped below the one cycle floor.
        assertEquals(10, totalReduction);
        assertEquals(0L, carry);
    }

    @Test
    public void eggCyclesFloorClipsOnlyTheExcessAndKeepsTheRestAsBoundedCarry() {
        // A two-cycle egg with a full carry (99) at five percent: numerator 109 ->
        // one cycle off leaves one, carry resets to the 9 remainder - never below one.
        PixelmonWelfareRules.EggBonus floored = PixelmonWelfareRules.eggCyclesWithCarry(2, 5, 99L);
        assertEquals(1, floored.cycles());
        assertEquals(9L, floored.carry());
        assertTrue(floored.hasBonus());
        // A 100-cycle egg with an oversized carry is clamped before use and still loses
        // only what the five percent cap allows on one egg.
        PixelmonWelfareRules.EggBonus capped = PixelmonWelfareRules.eggCyclesWithCarry(100, 80, 10_000L);
        assertEquals(95, capped.cycles());
        assertTrue(capped.carry() >= 0L && capped.carry() <= PixelmonWelfareRules.MAX_EGG_CARRY);
    }

    @Test
    public void eggCyclesCarrySurvivesEggsThatAreLeftAlone() {
        // A one-cycle egg cannot be shortened, and the remainder from earlier eggs must
        // not be thrown away by it.
        PixelmonWelfareRules.EggBonus floored = PixelmonWelfareRules.eggCyclesWithCarry(1, 5, 75L);
        assertFalse(floored.hasBonus());
        assertEquals(1, floored.cycles());
        assertEquals(75L, floored.carry());
        // A disabled feature also leaves the carry untouched.
        PixelmonWelfareRules.EggBonus disabled = PixelmonWelfareRules.eggCyclesWithCarry(20, 0, 60L);
        assertEquals(20, disabled.cycles());
        assertEquals(60L, disabled.carry());
        // No cycle data: the carry waits for the next real egg.
        PixelmonWelfareRules.EggBonus zero = PixelmonWelfareRules.eggCyclesWithCarry(0, 5, 80L);
        assertEquals(0, zero.cycles());
        assertFalse(zero.hasBonus());
        assertEquals(80L, zero.carry());
        PixelmonWelfareRules.EggBonus negative = PixelmonWelfareRules.eggCyclesWithCarry(-3, 5, 0L);
        assertEquals(-3, negative.cycles());
        assertFalse(negative.hasBonus());
    }

    @Test
    public void eggCyclesWithCarryClampsTheConfiguredPercentAndOversizedCarry() {
        // Eighty percent is capped at five: a 100-cycle egg loses exactly five cycles.
        PixelmonWelfareRules.EggBonus capped = PixelmonWelfareRules.eggCyclesWithCarry(100, 80, 0L);
        assertEquals(95, capped.cycles());
        assertEquals(0L, capped.carry());
        // An oversized carry is clamped before use and can never take more than the cap.
        PixelmonWelfareRules.EggBonus huge = PixelmonWelfareRules.eggCyclesWithCarry(100, 5, 10_000L);
        assertEquals(95, huge.cycles());
        assertTrue(huge.carry() >= 0L && huge.carry() <= PixelmonWelfareRules.MAX_EGG_CARRY);
        assertTrue(PixelmonWelfareRules.eggCyclesWithCarry(100, 0, 10_000L).carry()
                <= PixelmonWelfareRules.MAX_EGG_CARRY);
    }
}

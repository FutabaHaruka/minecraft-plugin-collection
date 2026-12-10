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
}

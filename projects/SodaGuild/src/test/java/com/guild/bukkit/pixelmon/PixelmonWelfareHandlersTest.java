package com.guild.bukkit.pixelmon;

import com.pixelmonmod.pixelmon.api.events.BreedEvent;
import org.junit.Test;

import java.util.UUID;
import java.util.function.ToIntFunction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The egg hatching hook: fractional cycle carry, once-per-egg dedup and failure safety.
 *
 * <p>The native {@code BreedEvent$CollectEgg} is replaced by a stand-in with the same
 * class name and the same accessors, so the real reflection path of
 * {@link PixelmonWelfareHandlers#eggHatching} runs unchanged.</p>
 */
public class PixelmonWelfareHandlersTest {

    private static final UUID PLAYER = PixelmonTestSupport.PLAYER;

    private static PixelmonBuffRules eggRules(final int percent) {
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(true,
                PixelmonTestSupport.with(PixelmonTestSupport.features(), "egg-hatching",
                        PixelmonTestSupport.feature(true, "1:" + percent)));
        return new PixelmonBuffRules(settings, new ToIntFunction<UUID>() {
            @Override
            public int applyAsInt(UUID playerId) {
                return PLAYER.equals(playerId) ? 30 : 0;
            }
        });
    }

    private static PixelmonWelfareHandlers.Hook hook(int percent) throws Exception {
        return PixelmonWelfareHandlers.eggHatching(eggRules(percent));
    }

    private static BreedEvent.CollectEgg event(UUID eggId, int cycles) {
        return new BreedEvent.CollectEgg(PLAYER, new BreedEvent.Egg(eggId, cycles));
    }

    private static int cyclesOf(BreedEvent.CollectEgg event) {
        return event.getEgg().getEggCycles();
    }

    @Test
    public void smallPercentCarriesAcrossEggsInsteadOfTruncatingEveryTime() throws Exception {
        PixelmonWelfareHandlers.Hook hook = hook(5);
        int[] expected = {5, 5, 5, 4, 5, 5, 5, 4};
        for (int index = 0; index < expected.length; index++) {
            BreedEvent.CollectEgg event = event(UUID.randomUUID(), 5);
            boolean applied = hook.apply(event);
            assertEquals("egg " + index, expected[index], cyclesOf(event));
            assertEquals("egg " + index + " changed", expected[index] < 5, applied);
        }
    }

    @Test
    public void theSameEggIsNeverCountedTwice() throws Exception {
        PixelmonWelfareHandlers.Hook hook = hook(5);
        UUID id = UUID.randomUUID();
        BreedEvent.CollectEgg first = event(id, 5);
        assertFalse(hook.apply(first));
        assertEquals(5, cyclesOf(first));
        // A second CollectEgg for the same egg must not consume the carry again.
        BreedEvent.CollectEgg again = event(id, 5);
        assertFalse("a re-posted egg gets no second roll", hook.apply(again));
        assertEquals("the re-posted egg is left at five cycles", 5, cyclesOf(again));
        // Three of the following fresh eggs still hit the fourth-egg threshold: the carry
        // was advanced once by this egg, not twice.
        assertEquals(5, deposit(hook, 5));
        assertEquals(5, deposit(hook, 5));
        assertEquals(4, deposit(hook, 5));
    }

    private static int deposit(PixelmonWelfareHandlers.Hook hook, int nativeCycles) throws Exception {
        BreedEvent.CollectEgg event = event(UUID.randomUUID(), nativeCycles);
        hook.apply(event);
        return cyclesOf(event);
    }

    @Test
    public void eachPlayerKeepsAnIndependentCarry() throws Exception {
        PixelmonWelfareHandlers.Hook hook = hook(5);
        // The other player has no guild level, so no bonus and no carry is kept for them.
        UUID other = PixelmonTestSupport.OTHER_PLAYER;
        for (int index = 0; index < 4; index++) {
            BreedEvent.CollectEgg mine = event(UUID.randomUUID(), 5);
            boolean applied = hook.apply(mine);
            assertEquals("my egg " + index, index == 3 ? 4 : 5, cyclesOf(mine));
            assertEquals(index == 3, applied);
            BreedEvent.CollectEgg theirs = new BreedEvent.CollectEgg(other,
                    new BreedEvent.Egg(UUID.randomUUID(), 5));
            assertFalse("no bonus for the other player", hook.apply(theirs));
            assertEquals(5, cyclesOf(theirs));
        }
    }

    @Test
    public void anEggThatCannotBeShortenedLeavesTheCarryAlone() throws Exception {
        PixelmonWelfareHandlers.Hook hook = hook(5);
        BreedEvent.CollectEgg last = event(UUID.randomUUID(), 1);
        assertFalse(hook.apply(last));
        assertEquals(1, cyclesOf(last));
        // A zero-cycle egg is data-less: left as-is, the carry waits for the next real egg.
        BreedEvent.CollectEgg none = event(UUID.randomUUID(), 0);
        assertFalse(hook.apply(none));
        assertEquals(0, cyclesOf(none));
    }

    @Test
    public void aRejectedSetterDoesNotConsumeTheCarryOrClaimTheEgg() throws Exception {
        final PixelmonWelfareHandlers.Hook hook = hook(5);
        // First three eggs at five cycles carry 25, 50, 75; the fourth is owed a cycle.
        for (int index = 0; index < 3; index++) {
            assertEquals(5, deposit(hook, 5));
        }
        // The fourth egg's setter throws: the carry must stay at 75, the egg stays untouched.
        final UUID failingId = UUID.randomUUID();
        BreedEvent.Egg failing = new BreedEvent.Egg(failingId, 5) {
            @Override
            public void setEggCycles(Integer cycles) {
                throw new IllegalStateException("simulated native failure");
            }
        };
        boolean threw = false;
        try {
            hook.apply(new BreedEvent.CollectEgg(PLAYER, failing));
        } catch (Exception expected) {
            threw = true;
        }
        assertTrue("the failure must propagate to the adapter for its own counter", threw);
        // A fresh egg with the same carry lands on 4: the carry survived the failed setter.
        BreedEvent.CollectEgg next = event(UUID.randomUUID(), 5);
        assertTrue(hook.apply(next));
        assertEquals("the carry survived the failed setter", 4, cyclesOf(next));
    }
}

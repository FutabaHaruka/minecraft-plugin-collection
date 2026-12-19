package com.guild.bukkit.pixelmon;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Focused tests for the move skill cooldown chain.
 *
 * <p>No Pixelmon, Forge or CatServer class is needed: the native shapes are reproduced with
 * test-local types keeping the exact contract the reflection layer relies on - a shared
 * listener list with HIGHEST..LOWEST phases, an {@code EventPriority}-like enum, a listener
 * interface, a {@code UseMoveSkillEvent} with a public {@code Consumer handler} field, and a
 * cooldown event with {@code cooldownTicks} and an inherited {@code isCanceled()}. The dispatch
 * order mirrors the verified CatServer behaviour: the Bukkit wrapper runs first, then the Forge
 * listener list is read (a listener registered during the wrapper is part of that post) and
 * invoked HIGHEST to LOWEST, so the late observer runs after every other Forge listener.</p>
 */
public class PixelmonMoveSkillCooldownTest {

    private static final int BUS = 3;

    // ------------------------------------------------------------------ registration

    @Test
    public void lateObserverIsInstalledOnceAtLowestAndRemovedOnClose() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));

        chain.observe(event, null);
        chain.observe(event, null);

        assertEquals(1, list.registers);
        assertEquals(BUS, list.lastBus);
        assertEquals(FakePriority.LOWEST, list.lastPriority);
        assertNotNull(list.lastListener);
        assertTrue(chain.isInstalled());
        assertEquals("late observer installed", chain.getDiagnostic());

        chain.close();
        chain.close();

        assertEquals(1, list.unregisters);
        assertFalse(chain.isInstalled());
        assertEquals("late observer removed", chain.getDiagnostic());
    }

    @Test
    public void busIdFailureIsRecordedAndNothingIsRegistered() throws Exception {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        PixelmonForgeObserver noBusId = new PixelmonForgeObserver(new PixelmonForgeObserver.BusIdSource() {
            @Override
            public int resolve() throws Exception {
                throw new NoSuchFieldException("EventBus.busID");
            }
        });
        PixelmonMoveSkillCooldown chain = new PixelmonMoveSkillCooldown(
                FakeUseEvent.class, FakeCooldown.class, flag(true), flag(true), new FakeRule(), noBusId);

        chain.observe(event, null);

        assertFalse(chain.isInstalled());
        assertTrue(chain.getDiagnostic(), chain.getDiagnostic().contains("late observer unavailable"));
        assertTrue(chain.getDiagnostic(), chain.getDiagnostic().contains("busID"));
        assertEquals(0, list.registers);
    }

    @Test
    public void registrationFailureLeavesTheNativePathWorking() throws Exception {
        FakeListenerList list = new FakeListenerList();
        list.failRegister = true;
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));

        chain.observe(event, null);

        assertFalse(chain.isInstalled());
        assertTrue(chain.getDiagnostic(), chain.getDiagnostic().contains("late observer unavailable"));
        assertEquals(0, list.registers);

        // The regular MoveSkillCooldownEvent path is a different code path and still applies.
        FakeCooldown cooldown = new FakeCooldown(100);
        assertTrue(chain.handleCooldownEvent(cooldown));
        assertEquals(80, cooldown.ticks);
        assertEquals(1, rule.applied);

        chain.close();
        chain.close();
    }

    @Test
    public void layoutMismatchIsRejectedBeforeUse() {
        try {
            new PixelmonMoveSkillCooldown(WrongHandlerEvent.class, FakeCooldown.class,
                    flag(true), flag(true), new FakeRule(), new PixelmonForgeObserver());
            fail("a non-Consumer handler field must be rejected");
        } catch (Exception expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("handler"));
        }
        try {
            new PixelmonMoveSkillCooldown(NoCanceledEvent.class, FakeCooldown.class,
                    flag(true), flag(true), new FakeRule(), new PixelmonForgeObserver());
            fail("a missing isCanceled() must be rejected");
        } catch (Exception expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("isCanceled"));
        }
    }

    // ------------------------------------------------------------------ null handler

    @Test
    public void nullHandlerIsLeftAloneSoTheBusPathStaysInCharge() throws Exception {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        final int[] applied = new int[1];

        chain.observe(event, new Runnable() {
            @Override
            public void run() {
                applied[0]++;
            }
        });
        post(list, event);

        assertNull(event.handler);
        assertEquals(0, rule.calls);
        assertEquals(0, applied[0]);

        // Pixelmon then posts MoveSkillCooldownEvent on the bus: the regular path handles it.
        FakeCooldown cooldown = new FakeCooldown(100);
        assertTrue(chain.handleCooldownEvent(cooldown));
        assertEquals(80, cooldown.ticks);
        assertEquals(1, rule.applied);
        assertEquals(0, applied[0]);
    }

    // ------------------------------------------------------------------ chained handler

    @Test
    public void handlerSetByAnotherModIsChainedAndTheOriginalRunsFirstThenTheRuleShortens() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        final int[] applied = new int[1];
        final List<Integer> seen = new ArrayList<Integer>();
        Consumer<Object> modHandler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
                seen.add(Integer.valueOf(((FakeCooldown) cooldown).ticks));
                ((FakeCooldown) cooldown).ticks = 55;      // the mod's own legitimate change
            }
        };
        list.register(BUS, FakePriority.NORMAL, new FakeListener() {
            @Override
            public void invoke(Object nativeEvent) {
                ((FakeUseEvent) nativeEvent).handler = modHandler;
            }
        });

        chain.observe(event, new Runnable() {
            @Override
            public void run() {
                applied[0]++;
            }
        });
        post(list, event);

        assertNotNull(event.handler);
        assertTrue("the mod callback must be wrapped, not replaced", event.handler != modHandler);

        FakeCooldown cooldown = new FakeCooldown(100);
        event.handler.accept(cooldown);

        assertEquals(1, seen.size());
        assertEquals(100, seen.get(0).intValue());   // the original ran first, on the native value
        assertEquals(44, cooldown.ticks);            // then the rule shortened 55 by 20 percent
        assertEquals(1, rule.calls);
        assertEquals(1, rule.applied);
        assertEquals(1, applied[0]);
    }

    @Test
    public void originalHandlerExceptionPropagatesAndTheRuleIsNotApplied() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        final RuntimeException boom = new RuntimeException("mod handler failed");
        final int[] calls = new int[1];
        event.handler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
                calls[0]++;
                throw boom;
            }
        };

        chain.observe(event, null);
        post(list, event);
        FakeCooldown cooldown = new FakeCooldown(100);
        try {
            event.handler.accept(cooldown);
            fail("the original exception must propagate unchanged");
        } catch (RuntimeException thrown) {
            assertSame(boom, thrown);
        }

        assertEquals(100, cooldown.ticks);
        assertEquals(0, rule.calls);
        assertEquals(1, calls[0]);
    }

    @Test
    public void cooldownEventCancelledByTheModHandlerSkipsTheRule() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        final int[] calls = new int[1];
        event.handler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
                calls[0]++;
                ((FakeCooldown) cooldown).canceled = true;
            }
        };

        chain.observe(event, null);
        post(list, event);
        FakeCooldown cooldown = new FakeCooldown(100);
        event.handler.accept(cooldown);

        assertEquals(1, calls[0]);
        assertEquals(100, cooldown.ticks);
        assertEquals(0, rule.calls);
    }

    @Test
    public void nonPositiveCooldownIsLeftUnchangedAndNotCounted() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        final int[] applied = new int[1];
        event.handler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
                ((FakeCooldown) cooldown).ticks = 0;      // the mod made the cooldown instant
            }
        };

        chain.observe(event, new Runnable() {
            @Override
            public void run() {
                applied[0]++;
            }
        });
        post(list, event);
        FakeCooldown cooldown = new FakeCooldown(100);
        event.handler.accept(cooldown);

        assertEquals(0, cooldown.ticks);
        assertEquals(1, rule.calls);
        assertEquals(0, rule.applied);
        assertEquals(0, applied[0]);
    }

    @Test
    public void cooldownEventAlreadyHandledOnTheNativePathIsNotShortenedTwice() throws Exception {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        final int[] modCalls = new int[1];
        event.handler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
                modCalls[0]++;
            }
        };

        chain.observe(event, null);
        post(list, event);

        FakeCooldown cooldown = new FakeCooldown(100);
        assertTrue(chain.handleCooldownEvent(cooldown));
        assertEquals(80, cooldown.ticks);
        assertEquals(1, rule.applied);

        event.handler.accept(cooldown);

        assertEquals(80, cooldown.ticks);
        assertEquals(1, rule.applied);
        assertEquals(1, rule.calls);
        assertEquals(1, modCalls[0]);
    }

    @Test
    public void cooldownEventPostedBackByTheModHandlerIsNotShortenedTwice() throws Exception {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        final FakeRule rule = new FakeRule();
        final PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        final boolean[] reposted = new boolean[1];
        final int[] modCalls = new int[1];
        event.handler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
                modCalls[0]++;
                try {
                    // A mod re-posting the same cooldown event on the bus must not double it.
                    assertTrue(chain.handleCooldownEvent(cooldown));
                    reposted[0] = true;
                } catch (Exception error) {
                    throw new IllegalStateException(error);
                }
            }
        };

        chain.observe(event, null);
        post(list, event);
        FakeCooldown cooldown = new FakeCooldown(100);
        event.handler.accept(cooldown);

        assertEquals(80, cooldown.ticks);
        assertEquals(1, rule.applied);
        assertEquals(1, rule.calls);
        assertTrue(reposted[0]);
        assertEquals(1, modCalls[0]);
    }

    @Test
    public void sameEventObservedTwiceIsOnlyWrappedOnce() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        final int[] modCalls = new int[1];
        event.handler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
                modCalls[0]++;
            }
        };

        chain.observe(event, null);
        post(list, event);
        Consumer<Object> wrapped = event.handler;
        chain.observe(event, null);
        post(list, event);

        assertSame(wrapped, event.handler);
        FakeCooldown cooldown = new FakeCooldown(100);
        event.handler.accept(cooldown);
        assertEquals(1, modCalls[0]);
        assertEquals(80, cooldown.ticks);
        assertEquals(1, rule.applied);
    }

    // ------------------------------------------------------------------ guards

    @Test
    public void canceledUseEventIsLeftAlone() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        event.canceled = true;
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        Consumer<Object> modHandler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
            }
        };
        event.handler = modHandler;

        chain.observe(event, null);
        post(list, event);

        assertSame(modHandler, event.handler);
        assertEquals(0, rule.calls);
    }

    @Test
    public void foreignThreadNeverInterferes() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        MutableFlag primary = new MutableFlag(true);
        PixelmonMoveSkillCooldown chain = chain(list, rule, primary, flag(true));
        Consumer<Object> modHandler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
            }
        };
        event.handler = modHandler;

        chain.observe(event, null);
        // The thread check is re-evaluated when the Forge dispatch reaches the observer.
        primary.value = false;
        post(list, event);

        assertSame(modHandler, event.handler);
        assertEquals(0, rule.calls);
    }

    @Test
    public void inactiveFeatureNeverInterferes() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        MutableFlag active = new MutableFlag(false);
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), active);
        final int[] calls = new int[1];
        Consumer<Object> modHandler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
                calls[0]++;
            }
        };
        event.handler = modHandler;

        chain.observe(event, null);
        post(list, event);

        assertEquals(0, list.registers);
        assertSame(modHandler, event.handler);
        assertEquals(0, rule.calls);

        // Turned on, wrapped, then turned off again: the callback still runs, the rule does not.
        active.value = true;
        chain.observe(event, null);
        post(list, event);
        assertTrue(event.handler != modHandler);
        active.value = false;
        FakeCooldown cooldown = new FakeCooldown(100);
        event.handler.accept(cooldown);
        assertEquals(1, calls[0]);
        assertEquals(100, cooldown.ticks);
        assertEquals(0, rule.calls);
    }

    @Test
    public void closedModuleLeavesTheModHandlerWorkingAndStopsObserving() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        final int[] calls = new int[1];
        Consumer<Object> modHandler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
                calls[0]++;
            }
        };
        event.handler = modHandler;

        chain.observe(event, null);
        post(list, event);
        assertTrue(event.handler != modHandler);

        chain.close();
        FakeCooldown cooldown = new FakeCooldown(100);
        event.handler.accept(cooldown);

        assertEquals(1, calls[0]);
        assertEquals(100, cooldown.ticks);
        assertEquals(0, rule.calls);
        assertEquals(1, list.unregisters);

        // After close, a fresh use event is neither observed nor armed.
        FakeUseEvent later = new FakeUseEvent(list);
        chain.observe(later, null);
        post(list, later);
        assertNull(later.handler);
    }

    // ------------------------------------------------------------------ exact class filter

    @Test
    public void unrelatedEventsAndSubclassesOnTheSharedListAreIgnored() {
        FakeListenerList list = new FakeListenerList();
        FakeUseEvent event = new FakeUseEvent(list);
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));
        Consumer<Object> modHandler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldown) {
            }
        };
        event.handler = modHandler;
        chain.observe(event, null);

        // Another event type on the same shared listener list keeps its own handler.
        FakeOtherEvent other = new FakeOtherEvent();
        Consumer<Object> otherHandler = new Consumer<Object>() {
            @Override
            public void accept(Object value) {
            }
        };
        other.handler = otherHandler;
        post(list, other);

        assertSame(otherHandler, other.handler);

        // A subclass of the native event is not the native event: exact class identity only.
        SubUseEvent sub = new SubUseEvent(list);
        sub.handler = modHandler;
        post(list, sub);

        assertSame(modHandler, sub.handler);
        assertEquals(0, rule.calls);

        // The real event in the same dispatch is still chained.
        post(list, event);
        assertTrue(event.handler != modHandler);
    }

    @Test
    public void observingAForeignEventInstallsNothing() {
        FakeListenerList list = new FakeListenerList();
        FakeRule rule = new FakeRule();
        PixelmonMoveSkillCooldown chain = chain(list, rule, flag(true), flag(true));

        chain.observe(new FakeOtherEvent(), null);
        chain.observe(new SubUseEvent(list), null);
        chain.observe(null, null);

        assertEquals(0, list.registers);
        assertFalse(chain.isInstalled());
        assertEquals(0, rule.calls);
    }

    // ------------------------------------------------------------------ adapter guards

    @Test
    public void unpreparedAdapterIgnoresMoveSkillObservationAndReportsIt() throws Exception {
        PixelmonNativeAdapter adapter = new PixelmonNativeAdapter(
                new PixelmonBuffRules(PixelmonBuffSettings.disabled(), null), flag(true));

        adapter.observeMoveSkill(new FakeUseEvent(new FakeListenerList()), new Runnable() {
            @Override
            public void run() {
            }
        });

        assertEquals("move skill late observer not prepared", adapter.getMoveSkillDiagnostics());
        assertFalse(adapter.handle(PixelmonFeature.MOVE_SKILL_COOLDOWN, new FakeCooldown(100)));
        adapter.close();
        adapter.close();
        assertEquals("closed", adapter.getMoveSkillDiagnostics());
    }

    // ------------------------------------------------------------------ fixtures

    private static PixelmonMoveSkillCooldown chain(FakeListenerList list, FakeRule rule,
                                                   BooleanSupplier primaryThread, BooleanSupplier active) {
        try {
            return new PixelmonMoveSkillCooldown(FakeUseEvent.class, FakeCooldown.class,
                    primaryThread, active, rule,
                    new PixelmonForgeObserver(new PixelmonForgeObserver.BusIdSource() {
                        @Override
                        public int resolve() {
                            return BUS;
                        }
                    }));
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static void post(FakeListenerList list, Object event) {
        for (FakeListener listener : list.getListeners(BUS)) {
            listener.invoke(event);
        }
    }

    private static BooleanSupplier flag(boolean value) {
        return new MutableFlag(value);
    }

    private static final class MutableFlag implements BooleanSupplier {
        private volatile boolean value;

        MutableFlag(boolean value) {
            this.value = value;
        }

        @Override
        public boolean getAsBoolean() {
            return value;
        }
    }

    /** Forge's EventPriority shape: HIGHEST runs first, LOWEST last. */
    private enum FakePriority {
        HIGHEST, HIGH, NORMAL, LOW, LOWEST
    }

    private interface FakeListener {
        void invoke(Object event);
    }

    /**
     * Forge's shared ListenerList shape: per-priority buckets rebuilt on register, listeners
     * returned HIGHEST..LOWEST, and register/unregister keyed by bus id.
     */
    private static final class FakeListenerList {
        private final List<FakeListener>[] buckets;
        private int registers;
        private int unregisters;
        private int lastBus;
        private FakePriority lastPriority;
        private FakeListener lastListener;
        private boolean failRegister;

        @SuppressWarnings("unchecked")
        FakeListenerList() {
            buckets = new List[FakePriority.values().length];
            for (int index = 0; index < buckets.length; index++) {
                buckets[index] = new ArrayList<FakeListener>();
            }
        }

        public void register(int busID, FakePriority priority, FakeListener listener) {
            if (failRegister) throw new IllegalStateException("listener list rejected the registration");
            registers++;
            lastBus = busID;
            lastPriority = priority;
            lastListener = listener;
            buckets[priority.ordinal()].add(listener);
        }

        public void unregister(int busID, FakeListener listener) {
            unregisters++;
            for (List<FakeListener> bucket : buckets) {
                bucket.remove(listener);
            }
        }

        public FakeListener[] getListeners(int busID) {
            List<FakeListener> ordered = new ArrayList<FakeListener>();
            for (FakePriority priority : FakePriority.values()) {
                ordered.addAll(buckets[priority.ordinal()]);
            }
            return ordered.toArray(new FakeListener[0]);
        }
    }

    /** Base of the fakes, mirroring the inherited Forge {@code Event.isCanceled()}. */
    public static class FakeEvent {
        boolean canceled;

        public boolean isCanceled() {
            return canceled;
        }
    }

    /** Pixelmon's UseMoveSkillEvent shape: public Consumer handler and a shared listener list. */
    public static class FakeUseEvent extends FakeEvent {
        public Consumer<Object> handler;
        private final FakeListenerList list;

        FakeUseEvent(FakeListenerList list) {
            this.list = list;
        }

        public Object getListenerList() {
            return list;
        }
    }

    private static final class SubUseEvent extends FakeUseEvent {
        SubUseEvent(FakeListenerList list) {
            super(list);
        }
    }

    /** An unrelated event on the same shared listener list; it also carries a handler field. */
    private static final class FakeOtherEvent extends FakeEvent {
        public Consumer<Object> handler;
    }

    private static final class WrongHandlerEvent extends FakeEvent {
        public Object handler;
    }

    private static final class NoCanceledEvent {
        public Consumer<Object> handler;
    }

    private static final class FakeCooldown extends FakeEvent {
        private int ticks;

        FakeCooldown(int ticks) {
            this.ticks = ticks;
        }
    }

    /** Stand-in for the verified guild rule: a 20 percent reduction of a positive cooldown. */
    private static final class FakeRule implements PixelmonMoveSkillCooldown.Rule {
        private int calls;
        private int applied;

        @Override
        public boolean apply(Object cooldownEvent) throws Exception {
            calls++;
            FakeCooldown cooldown = (FakeCooldown) cooldownEvent;
            if (cooldown.ticks <= 0) return false;
            int shortened = cooldown.ticks - (int) ((long) cooldown.ticks * 20L / 100L);
            if (shortened == cooldown.ticks) return false;
            cooldown.ticks = shortened;
            applied++;
            return true;
        }
    }
}

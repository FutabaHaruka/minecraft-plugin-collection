package com.guild.bukkit.pixelmon;

import com.pixelmonmod.pixelmon.api.events.moveskills.MoveSkillCooldownEvent;
import com.pixelmonmod.pixelmon.api.events.moveskills.UseMoveSkillEvent;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * The reserved {@code UseMoveSkillEvent} path of the listener.
 *
 * <p>These tests use the exact native class names of Pixelmon 8.4.2 through tiny test
 * stand-ins, so they prove the listener hands the raw event to the adapter's late-observer
 * entry point before the unknown-feature return, and leaves every other event path alone.</p>
 */
public class PixelmonForgeListenerTest {

    private static final UUID PLAYER = PixelmonTestSupport.PLAYER;

    /** Minimal Bukkit wrapper the listener reads {@code getForgeEvent()} from. */
    public static final class FakeWrapper extends Event {

        private static final HandlerList HANDLERS = new HandlerList();
        private final FakeForgeEvent forgeEvent;

        public FakeWrapper(FakeForgeEvent forgeEvent) {
            this.forgeEvent = forgeEvent;
        }

        public FakeForgeEvent getForgeEvent() {
            return forgeEvent;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

    /** A raw event that is not one of the known Pixelmon events. */
    public static final class FakeNativeEvent extends FakeForgeEvent {

        public FakeNativeEvent(boolean canceled) {
            super(canceled);
        }
    }

    private static PixelmonNativeAdapter adapter(boolean primaryThread) {
        PixelmonBuffSettings settings = PixelmonTestSupport.settings(true,
                PixelmonTestSupport.with(PixelmonTestSupport.features(), "move-skill-cooldown",
                        PixelmonTestSupport.feature(true, "1:5")));
        PixelmonBuffRules rules = new PixelmonBuffRules(settings, new java.util.function.ToIntFunction<UUID>() {
            @Override
            public int applyAsInt(UUID playerId) {
                return PLAYER.equals(playerId) ? 30 : 0;
            }
        });
        return new PixelmonNativeAdapter(rules, new java.util.function.BooleanSupplier() {
            private final boolean value = primaryThread;

            @Override
            public boolean getAsBoolean() {
                return value;
            }
        });
    }

    private static PixelmonForgeListener listener(PixelmonNativeAdapter adapter) throws Exception {
        return new PixelmonForgeListener(adapter, FakeWrapper.class);
    }

    /**
     * Installs a late observer chain on the adapter so observeMoveSkill has something to
     * arm: a fake observer remembers the sink, and the chain's rule always applies.
     */
    private static PixelmonMoveSkillCooldown chain(final PixelmonMoveSkillCooldown.EventSink[] sinkOut)
            throws Exception {
        return new PixelmonMoveSkillCooldown(UseMoveSkillEvent.class, MoveSkillCooldownEvent.class,
                new java.util.function.BooleanSupplier() {
                    @Override
                    public boolean getAsBoolean() {
                        return true;
                    }
                },
                new java.util.function.BooleanSupplier() {
                    @Override
                    public boolean getAsBoolean() {
                        return true;
                    }
                },
                new PixelmonMoveSkillCooldown.Rule() {
                    @Override
                    public boolean apply(Object cooldownEvent) {
                        return true;
                    }
                },
                new PixelmonMoveSkillCooldown.LateObserver() {
                    @Override
                    public void install(Object useEvent, PixelmonMoveSkillCooldown.EventSink sink) {
                        sinkOut[0] = sink;
                    }

                    @Override
                    public void uninstall() {
                    }
                });
    }

    private static void setChain(PixelmonNativeAdapter adapter, PixelmonMoveSkillCooldown chain) throws Exception {
        Field field = PixelmonNativeAdapter.class.getDeclaredField("moveSkill");
        field.setAccessible(true);
        field.set(adapter, chain);
    }

    @Test
    public void useMoveSkillEventArmsTheLateObserverBeforeTheUnknownFeatureReturn() throws Exception {
        PixelmonNativeAdapter adapter = adapter(true);
        final PixelmonMoveSkillCooldown.EventSink[] sink = new PixelmonMoveSkillCooldown.EventSink[1];
        setChain(adapter, chain(sink));
        PixelmonForgeListener listener = listener(adapter);
        UseMoveSkillEvent use = new UseMoveSkillEvent();
        // Another mod installed a cooldown callback; the late observer wraps it.
        use.handler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldownEvent) {
            }
        };
        listener.onForgeEvent(new FakeWrapper(use));
        assertNotNull("the listener must arm the native use event", sink[0]);
        // The late Forge observer delivers the same event: the guild rule applies and the
        // listener's callback counts it against the move skill cooldown feature.
        sink[0].accept(use);
        @SuppressWarnings("unchecked")
        Consumer<Object> chained = (Consumer<Object>) use.handler;
        chained.accept(new MoveSkillCooldownEvent());
        assertEquals(1L, listener.getApplied(PixelmonFeature.MOVE_SKILL_COOLDOWN));
        assertEquals(1L, listener.getAppliedEvents());
    }

    @Test
    public void aCanceledUseMoveSkillEventNeverReachesTheAdapter() throws Exception {
        PixelmonNativeAdapter adapter = adapter(true);
        final PixelmonMoveSkillCooldown.EventSink[] sink = new PixelmonMoveSkillCooldown.EventSink[1];
        setChain(adapter, chain(sink));
        PixelmonForgeListener listener = listener(adapter);
        UseMoveSkillEvent use = new UseMoveSkillEvent(true);
        use.handler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldownEvent) {
            }
        };
        listener.onForgeEvent(new FakeWrapper(use));
        assertEquals("nothing is armed for a cancelled event", null, sink[0]);
        assertEquals(1L, listener.getCanceledEvents());
        assertEquals(0L, listener.getApplied(PixelmonFeature.MOVE_SKILL_COOLDOWN));
    }

    @Test
    public void anOffThreadUseMoveSkillEventIsSkippedNotQueued() throws Exception {
        PixelmonNativeAdapter adapter = adapter(false);
        final PixelmonMoveSkillCooldown.EventSink[] sink = new PixelmonMoveSkillCooldown.EventSink[1];
        setChain(adapter, chain(sink));
        PixelmonForgeListener listener = listener(adapter);
        UseMoveSkillEvent use = new UseMoveSkillEvent(false);
        use.handler = new Consumer<Object>() {
            @Override
            public void accept(Object cooldownEvent) {
            }
        };
        listener.onForgeEvent(new FakeWrapper(use));
        assertEquals("nothing is armed from a foreign thread", null, sink[0]);
        assertEquals(1L, listener.getOffThreadEvents());
        assertEquals(0L, listener.getApplied(PixelmonFeature.MOVE_SKILL_COOLDOWN));
    }

    @Test
    public void anUnrelatedUnknownEventStaysIgnoredAsBefore() throws Exception {
        PixelmonNativeAdapter adapter = adapter(true);
        PixelmonForgeListener listener = listener(adapter);
        listener.onForgeEvent(new FakeWrapper(new FakeNativeEvent(false)));
        assertEquals(1L, listener.getWrapperEvents());
        assertEquals(0L, listener.getAppliedEvents());
        assertEquals(0L, listener.getCallbackErrors());
    }
}

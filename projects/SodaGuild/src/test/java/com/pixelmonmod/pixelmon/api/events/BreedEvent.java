package com.pixelmonmod.pixelmon.api.events;

import java.util.UUID;

/**
 * Test stand-in for the native {@code BreedEvent} of Pixelmon 8.4.2, holding only the
 * {@code CollectEgg} child the egg hatching hook resolves.
 *
 * <p>The child carries the public {@code owner} UUID field and the {@code getEgg()}
 * accessor the handler reads; the egg only exposes the four members the handler uses.</p>
 */
public class BreedEvent {

    /** Test child mirroring {@code BreedEvent$CollectEgg}. */
    public static class CollectEgg {

        public final UUID owner;
        private Egg egg;

        public CollectEgg(UUID owner, Egg egg) {
            this.owner = owner;
            this.egg = egg;
        }

        public Egg getEgg() {
            return egg;
        }
    }

    /** Minimal egg the handler mutates through its own accessors. */
    public static class Egg {

        private final UUID id;
        private boolean egg = true;
        private int cycles;

        public Egg(UUID id, int cycles) {
            this.id = id;
            this.cycles = cycles;
        }

        public boolean isEgg() {
            return egg;
        }

        public int getEggCycles() {
            return cycles;
        }

        public void setEggCycles(Integer cycles) {
            this.cycles = cycles == null ? 0 : cycles.intValue();
        }

        public UUID getUUID() {
            return id;
        }
    }
}

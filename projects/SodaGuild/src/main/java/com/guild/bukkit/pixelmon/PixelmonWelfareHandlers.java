package com.guild.bukkit.pixelmon;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The two extra optional Pixelmon hooks: guild EV gain and ranch egg hatching.
 *
 * <p>They live outside {@link PixelmonNativeAdapter} only so the supplemental features stay
 * in one file with the arithmetic they rely on in {@link PixelmonWelfareRules}. The adapter
 * still owns the switch, the thread guard and the per feature failure handling; it resolves
 * these hooks once and delegates the event here.</p>
 *
 * <p>Every member is verified at resolve time, so a Pixelmon build with a different layout
 * disables exactly one feature instead of applying a wrong value. Both hooks keep only small,
 * bounded bookkeeping maps that are dropped together with the hook itself.</p>
 */
final class PixelmonWelfareHandlers {

    private static final String PACKAGE = "com.pixelmonmod.pixelmon.";

    /** Bounded so a long uptime cannot leak one entry per Pokemon or per egg. */
    private static final int MAX_TRACKED_POKEMON = 512;
    private static final int MAX_TRACKED_EGGS = 256;
    private static final int MAX_TRACKED_EGG_PLAYERS = 512;

    private PixelmonWelfareHandlers() {
    }

    /** One verified event transformation; the adapter wraps it in its own handler. */
    interface Hook {
        boolean apply(Object event) throws Exception;
    }

    // ---------------------------------------------------------------- extra EVs

    static Hook extraEvs(final PixelmonBuffRules rules) throws Exception {
        if (rules == null) throw new NullPointerException("rules");
        Class<?> eventClass = load("api.events.pokemon.EVsGainedEvent");
        Field evs = eventClass.getField("evs");
        if (evs.getType() != int[].class || Modifier.isStatic(evs.getModifiers())) {
            throw new NoSuchFieldException("EVsGainedEvent.evs is not an instance int[]");
        }
        // Book and item sources post the Item subclass only; they are not battle gains.
        Class<?> itemClass = load("api.events.pokemon.EVsGainedEvent$Item");
        if (itemClass == eventClass || !eventClass.isAssignableFrom(itemClass)) {
            throw new NoSuchFieldException("EVsGainedEvent$Item is not an EVsGainedEvent");
        }
        Field pokemon = eventClass.getField("pokemon");
        Method owner = ownerAccessor(pokemon.getType());
        Method pokemonId = uuidAccessor(pokemon.getType());
        final Map<UUID, long[]> carries = new LinkedHashMap<UUID, long[]>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<UUID, long[]> eldest) {
                return size() > MAX_TRACKED_POKEMON;
            }
        };
        return new Hook() {
            @Override
            public boolean apply(Object event) throws Exception {
                if (event == null || itemClass.isInstance(event)) return false;
                Object nativePokemon = pokemon.get(event);
                if (nativePokemon == null) return false;
                UUID playerId = playerIdOf(owner.invoke(nativePokemon));
                if (playerId == null) return false;
                int percent = rules.percentFor(PixelmonBuffSettings.Feature.EXTRA_EVS, playerId);
                if (percent <= 0) return false;
                int[] current = (int[]) evs.get(event);
                if (current == null || current.length != PixelmonWelfareRules.EV_SLOTS) return false;
                Object id = pokemonId.invoke(nativePokemon);
                if (!(id instanceof UUID)) return false;
                UUID tracked = (UUID) id;

                long[] held = carries.get(tracked);
                long carry = held == null ? 0L : held[0];
                PixelmonWelfareRules.EvBonus bonus = PixelmonWelfareRules.extraEvs(current, percent, carry);
                if (bonus.carry() == 0L) {
                    carries.remove(tracked);
                } else {
                    carries.put(tracked, new long[]{bonus.carry()});
                }
                if (!bonus.hasBonus()) return false;
                // The field is final, the array is not: the event reads this array back.
                for (int slot = 0; slot < PixelmonWelfareRules.EV_SLOTS; slot++) {
                    int extra = bonus.extraAt(slot);
                    if (extra > 0) current[slot] = current[slot] + extra;
                }
                return true;
            }
        };
    }

    // ---------------------------------------------------------------- egg hatching

    static Hook eggHatching(final PixelmonBuffRules rules) throws Exception {
        if (rules == null) throw new NullPointerException("rules");
        Class<?> eventClass = load("api.events.BreedEvent$CollectEgg");
        Field ownerField = eventClass.getField("owner");
        if (ownerField.getType() != UUID.class) {
            throw new NoSuchFieldException("BreedEvent.owner is not a UUID");
        }
        Method getEgg = eventClass.getMethod("getEgg");
        Class<?> eggClass = getEgg.getReturnType();
        Method isEgg = eggClass.getMethod("isEgg");
        if (isEgg.getReturnType() != boolean.class) {
            throw new NoSuchMethodException("Pokemon.isEgg() is not a boolean");
        }
        Method getCycles = eggClass.getMethod("getEggCycles");
        if (getCycles.getReturnType() != int.class) {
            throw new NoSuchMethodException("Pokemon.getEggCycles() is not an int");
        }
        Method setCycles = eggClass.getMethod("setEggCycles", Integer.class);
        Method eggId = uuidAccessor(eggClass);
        // One entry per egg already processed: guards against a re-posted CollectEgg for
        // the same egg, and is bounded so long uptime cannot leak eggs.
        final Map<UUID, Boolean> claimed = new LinkedHashMap<UUID, Boolean>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<UUID, Boolean> eldest) {
                return size() > MAX_TRACKED_EGGS;
            }
        };
        // Fractional remainder per player in percent units (0..99), so a small configured
        // percent still reaches its long run value instead of truncating to zero on every
        // egg. Entries are evicted oldest-first, keeping the bookkeeping bounded.
        final Map<UUID, Long> eggCarries = new LinkedHashMap<UUID, Long>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<UUID, Long> eldest) {
                return size() > MAX_TRACKED_EGG_PLAYERS;
            }
        };
        return new Hook() {
            @Override
            public boolean apply(Object event) throws Exception {
                if (event == null) return false;
                Object egg = getEgg.invoke(event);
                if (egg == null) return false;
                if (!((Boolean) isEgg.invoke(egg)).booleanValue()) return false;
                Object id = eggId.invoke(egg);
                if (!(id instanceof UUID)) return false;
                UUID tracked = (UUID) id;
                // A re-posted CollectEgg for the same egg never gets a second roll.
                if (claimed.containsKey(tracked)) return false;
                Object owner = ownerField.get(event);
                if (!(owner instanceof UUID)) return false;
                UUID playerId = (UUID) owner;
                int percent = rules.percentFor(PixelmonBuffSettings.Feature.EGG_HATCHING, playerId);
                int nativeCycles = ((Integer) getCycles.invoke(egg)).intValue();
                Long held = eggCarries.get(playerId);
                long carry = held == null ? 0L : held.longValue();
                PixelmonWelfareRules.EggBonus bonus = PixelmonWelfareRules.eggCyclesWithCarry(nativeCycles, percent, carry);
                int target = bonus.cycles();
                if (bonus.hasBonus() && target != nativeCycles) {
                    // A rejected setter (instant hatch, missing member) must never consume
                    // the carry nor mark the egg as handled: commit only once it changed.
                    setCycles.invoke(egg, Integer.valueOf(target));
                    putCarry(eggCarries, playerId, bonus.carry());
                    claimed.put(tracked, Boolean.TRUE);
                    return true;
                }
                // Below the whole-cycle threshold or an egg that cannot be shortened: the
                // egg is left untouched, only its bounded remainder carries on.
                putCarry(eggCarries, playerId, bonus.carry());
                claimed.put(tracked, Boolean.TRUE);
                return false;
            }
        };
    }

    private static void putCarry(Map<UUID, Long> carries, UUID playerId, long carry) {
        if (carry == 0L) {
            carries.remove(playerId);
        } else {
            carries.put(playerId, Long.valueOf(carry));
        }
    }

    // ---------------------------------------------------------------- native access

    private static Class<?> load(String suffix) throws ClassNotFoundException {
        return Class.forName(PACKAGE + suffix, false, PixelmonWelfareHandlers.class.getClassLoader());
    }

    /** The owning player of a Pokemon: a UUID getter first, then the player entity getter. */
    private static Method ownerAccessor(Class<?> type) throws NoSuchMethodException {
        for (String name : new String[]{"getOwnerPlayerUUID", "getOwnerPlayer", "getOwnerTrainerUUID"}) {
            try {
                Method method = type.getMethod(name);
                Class<?> result = method.getReturnType();
                if (result == UUID.class || isPlayerLike(result)) return method;
            } catch (NoSuchMethodException ignored) {
                // try the next candidate
            }
        }
        throw new NoSuchMethodException(type.getName() + " has no owner accessor");
    }

    private static Method uuidAccessor(Class<?> type) throws NoSuchMethodException {
        Method method = type.getMethod("getUUID");
        if (method.getReturnType() != UUID.class) {
            throw new NoSuchMethodException(type.getName() + ".getUUID() does not return a UUID");
        }
        return method;
    }

    private static boolean isPlayerLike(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (current.getName().equals("net.minecraft.entity.player.EntityPlayerMP")) return true;
        }
        return false;
    }

    /** UUID of a native player or of a UUID value; null for anything else. */
    private static UUID playerIdOf(Object player) {
        if (player instanceof UUID) return (UUID) player;
        if (player == null) return null;
        for (String name : new String[]{"getUniqueID", "getUniqueId", "func_110124_au"}) {
            try {
                Method method = player.getClass().getMethod(name);
                if (method.getReturnType() != UUID.class) continue;
                Object value = method.invoke(player);
                if (value instanceof UUID) return (UUID) value;
            } catch (Throwable ignored) {
                // try the next candidate
            }
        }
        return null;
    }
}

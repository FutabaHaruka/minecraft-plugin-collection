package com.guild.bukkit.pixelmon;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Narrow, verified reflection layer for Pixelmon 8.4.2 (Pixelmon-1.12.2-8.4.2-universal).
 *
 * <p>Layouts below were checked with {@code javap -v -p -c -s} against the official jar:</p>
 * <pre>
 * ExperienceGainEvent            getType()   ExperienceGainType.BATTLE, getExperience/setExperience(int)
 *   .pokemon                     PokemonLink; getPlayerOwner() -> EntityPlayerMP, getSpecies()
 * CatchComboEvent$ComboIncrement getPlayer() EntityPlayerMP, getCombo() read-only, posted after the
 *                                count update; CatchCombo is the native field pair
 *   CaptureCombo                 private int captureCount (the only counter), getCurrentCombo()/
 *                                getCurrentSpecies(); onCapture() posts the event after the update
 *   PixelmonConfig.allowCatchCombo static boolean gate for the native combo
 * CaptureEvent$StartCapture      public final player field (CaptureEvent), getBallBonus()/setBallBonus(double)
 * BreedEvent$BreedingTicks       owner (UUID), getBreedingTicks()/setBreedingTicks(int)
 * MoveSkillCooldownEvent         pixelmon, cooldownTicks (public int)
 * UseMoveSkillEvent              pixelmon, moveSkill, data, handler (public Consumer, null unless
 *                                another mod called onCooldown(Consumer))
 *   MoveSkill.onUsed             posts UseMoveSkillEvent, then hands the MoveSkillCooldownEvent
 *                                to handler when set, else posts it on Pixelmon.EVENT_BUS
 * Pixelmon.EVENT_BUS             public static final EventBus; private final int busID
 * Pixelmon.storageManager        static IStorageManager; getParty(UUID) -> PlayerPartyStorage
 *   PlayerPartyStorage           public transient TransientData transientData
 *     TransientData              public CaptureCombo captureCombo
 * </pre>
 *
 * <p>The owner of a Pokemon is resolved through {@code PokemonLink.getPlayerOwner()}; a wild
 * Pokemon (no storage) yields null, so wild encounters never receive a guild bonus.</p>
 *
 * <p>All members are resolved once at start. Any mismatch rejects the feature before a single
 * event is handled, so a different Pixelmon build can never receive a half-applied change.</p>
 */
final class PixelmonNativeAdapter {

    private static final String PACKAGE = "com.pixelmonmod.pixelmon.";

    private final PixelmonBuffRules rules;
    private final BooleanSupplier primaryThread;
    private final Map<PixelmonFeature, Handler> handlers =
            new HashMap<PixelmonFeature, Handler>();
    private final Map<PixelmonFeature, String> skipped = new HashMap<PixelmonFeature, String>();
    /** Late move skill chain, or null when the feature is inactive or its layout mismatched. */
    private PixelmonMoveSkillCooldown moveSkill;
    private String moveSkillDiagnostic = "move skill late observer not prepared";

    PixelmonNativeAdapter(PixelmonBuffRules rules, BooleanSupplier primaryThread) {
        this.rules = rules;
        this.primaryThread = primaryThread;
    }

    boolean isPrimaryThread() {
        return primaryThread == null || primaryThread.getAsBoolean();
    }

    /** True when the feature was resolved and may modify events. */
    boolean isActive(PixelmonFeature feature) {
        return handlers.containsKey(feature);
    }

    Map<PixelmonFeature, String> getSkipped() { return skipped; }

    /** Resolves every enabled feature; failures are recorded per feature, not thrown. */
    void prepare() {
        PixelmonBuffSettings settings = rules.getSettings();
        for (PixelmonFeature feature : PixelmonFeature.values()) {
            if (!settings.isFeatureEnabled(feature.setting())) continue;
            try {
                Handler handler = resolve(feature);
                handlers.put(feature, handler);
            } catch (Throwable error) {
                skipped.put(feature, feature.setting().key() + " (" + describe(error) + ")");
            }
        }
        prepareMoveSkillCooldown();
    }

    /** Wires the move skill late observer; a layout mismatch only disables the handler chain. */
    private void prepareMoveSkillCooldown() {
        PixelmonMoveSkillCooldown previous = moveSkill;
        moveSkill = null;
        if (previous != null) previous.close();
        if (!handlers.containsKey(PixelmonFeature.MOVE_SKILL_COOLDOWN)) {
            moveSkillDiagnostic = "move skill cooldown feature inactive";
            return;
        }
        try {
            Class<?> useEvent = load("api.events.moveskills.UseMoveSkillEvent");
            Class<?> cooldownEvent = load("api.events.moveskills.MoveSkillCooldownEvent");
            moveSkill = new PixelmonMoveSkillCooldown(useEvent, cooldownEvent,
                    new BooleanSupplier() {
                        @Override
                        public boolean getAsBoolean() {
                            return isPrimaryThread();
                        }
                    },
                    new BooleanSupplier() {
                        @Override
                        public boolean getAsBoolean() {
                            return isActive(PixelmonFeature.MOVE_SKILL_COOLDOWN);
                        }
                    },
                    new PixelmonMoveSkillCooldown.Rule() {
                        @Override
                        public boolean apply(Object event) throws Exception {
                            Handler handler = handlers.get(PixelmonFeature.MOVE_SKILL_COOLDOWN);
                            return handler != null && handler.apply(event);
                        }
                    },
                    new PixelmonForgeObserver());
            moveSkillDiagnostic = "move skill late observer awaiting first use event";
        } catch (Throwable error) {
            moveSkill = null;
            moveSkillDiagnostic = "move skill late observer unavailable: " + describe(error);
        }
    }

    /** State of the move skill late observer, including any registration failure. */
    String getMoveSkillDiagnostics() {
        PixelmonMoveSkillCooldown current = moveSkill;
        return current == null ? moveSkillDiagnostic : current.getDiagnostic();
    }

    /**
     * Entry point {@link PixelmonForgeListener} calls for every native {@code UseMoveSkillEvent}
     * on the server thread. CatServer dispatches the Bukkit wrapper before the Forge listener
     * list is read, so the first call installs one late observer for this very dispatch.
     */
    public void observeMoveSkill(Object raw, Runnable onApplied) {
        PixelmonMoveSkillCooldown current = moveSkill;
        if (current != null) current.observe(raw, onApplied);
    }

    private Handler resolve(PixelmonFeature feature) throws Exception {
        switch (feature) {
            case BATTLE_EXPERIENCE:
                return resolveBattleExperience();
            case CATCH_COMBO_BASELINE:
                return resolveCatchCombo();
            case CAPTURE_RATE:
                return resolveCaptureRate();
            case BREEDING_SPEED:
                return resolveBreedingSpeed();
            case MOVE_SKILL_COOLDOWN:
                return resolveMoveSkillCooldown();
            case EXTRA_EVS:
                return resolveExtraEvs();
            case EGG_HATCHING:
                return resolveEggHatching();
            default:
                throw new NoSuchFieldException("unhandled feature " + feature);
        }
    }

    // ---------------------------------------------------------------- battle experience

    private Handler resolveBattleExperience() throws Exception {
        Class<?> eventClass = load("api.events.ExperienceGainEvent");
        Class<?> typeClass = load("api.enums.ExperienceGainType");
        Method getType = eventClass.getMethod("getType");
        if (getType.getReturnType() != typeClass) {
            throw new NoSuchMethodException("ExperienceGainEvent.getType() returns " + getType.getReturnType().getName());
        }
        Method getExperience = eventClass.getMethod("getExperience");
        Method setExperience = eventClass.getMethod("setExperience", int.class);
        Field pokemon = eventClass.getField("pokemon");
        Method getPlayerOwner = pokemon.getType().getMethod("getPlayerOwner");
        Object battle = enumConstant(typeClass, "BATTLE");
        return new Handler() {
            @Override
            public boolean apply(Object event) throws Exception {
                if (getType.invoke(event) != battle) return false;
                Object owner = getPlayerOwner.invoke(pokemon.get(event));
                UUID playerId = uniqueId(owner);
                if (playerId == null) return false;
                int base = ((Integer) getExperience.invoke(event)).intValue();
                int boosted = rules.applyBattleExperience(base, playerId);
                if (boosted == base) return false;
                setExperience.invoke(event, Integer.valueOf(boosted));
                return true;
            }
        };
    }

    // ---------------------------------------------------------------- capture combo

    private Handler resolveCatchCombo() throws Exception {
        Class<?> eventClass = load("api.events.battles.CatchComboEvent$ComboIncrement");
        Method getPlayer = eventClass.getMethod("getPlayer");
        Method getCombo = eventClass.getMethod("getCombo");
        if (getCombo.getReturnType() != int.class) {
            throw new NoSuchMethodException("ComboIncrement.getCombo() is not an int");
        }

        // The combo counter is only meaningful when Pixelmon's own catch combo is switched on.
        Class<?> configClass = load("config.PixelmonConfig");
        Field allowCatchCombo = configClass.getField("allowCatchCombo");
        if (!Modifier.isStatic(allowCatchCombo.getModifiers()) || allowCatchCombo.getType() != boolean.class) {
            throw new NoSuchFieldException("PixelmonConfig.allowCatchCombo is not a static boolean");
        }

        Class<?> storageManagerClass = load("api.storage.IStorageManager");
        Class<?> pixelmonClass = load("Pixelmon");
        Field storageManager = pixelmonClass.getField("storageManager");
        if (!Modifier.isStatic(storageManager.getModifiers())
                || !storageManagerClass.isAssignableFrom(storageManager.getType())) {
            throw new NoSuchFieldException("Pixelmon.storageManager is not an IStorageManager");
        }
        Method getParty = storageManagerClass.getMethod("getParty", UUID.class);
        Field transientData = getParty.getReturnType().getField("transientData");
        Class<?> comboClass = load("storage.playerData.CaptureCombo");
        Field captureCombo = transientData.getType().getField("captureCombo");
        if (captureCombo.getType() != comboClass) {
            throw new NoSuchFieldException("TransientData.captureCombo is not a CaptureCombo");
        }
        // The single verified counter field of CaptureCombo: private int captureCount.
        Field captureCount = comboClass.getDeclaredField("captureCount");
        if (captureCount.getType() != int.class || Modifier.isStatic(captureCount.getModifiers())) {
            throw new NoSuchFieldException("CaptureCombo.captureCount is not an instance int");
        }
        captureCount.setAccessible(true);
        Method getCurrentCombo = comboClass.getMethod("getCurrentCombo");
        Method getCurrentSpecies = comboClass.getMethod("getCurrentSpecies");
        Method getComboSpecies = eventClass.getMethod("getComboSpecies");
        if (getComboSpecies.getReturnType() != getCurrentSpecies.getReturnType()) {
            throw new NoSuchMethodException("combo species types do not match");
        }

        return new Handler() {
            @Override
            public boolean apply(Object event) throws Exception {
                if (!allowCatchCombo.getBoolean(null)) return false;
                int count = ((Integer) getCombo.invoke(event)).intValue();
                // Only the first capture of a chain is extended; later captures already build on it.
                if (count != 1) return false;
                UUID playerId = uniqueId(getPlayer.invoke(event));
                if (playerId == null) return false;
                int target = rules.comboCountAfterCapture(count, playerId);
                if (target == count) return false;

                Object manager = storageManager.get(null);
                if (manager == null) return false;
                Object party = getParty.invoke(manager, playerId);
                if (party == null) return false;
                Object data = transientData.get(party);
                if (data == null) return false;
                Object combo = captureCombo.get(data);
                if (combo == null) return false;
                // Guard against a stale event: the native chain must still be the one we saw.
                if (((Integer) getCurrentCombo.invoke(combo)).intValue() != count) return false;
                Object currentSpecies = getCurrentSpecies.invoke(combo);
                if (currentSpecies == null || currentSpecies != getComboSpecies.invoke(event)) return false;
                if (captureCount.getInt(combo) != count) return false;
                captureCount.setInt(combo, target);
                return true;
            }
        };
    }

    // ---------------------------------------------------------------- capture rate

    private Handler resolveCaptureRate() throws Exception {
        Class<?> eventClass = load("api.events.CaptureEvent$StartCapture");
        // CaptureEvent declares the capturing player as a public final field; there is no getPlayer().
        Field player = eventClass.getField("player");
        Method getBallBonus = eventClass.getMethod("getBallBonus");
        Method setBallBonus = eventClass.getMethod("setBallBonus", double.class);
        return new Handler() {
            @Override
            public boolean apply(Object event) throws Exception {
                UUID playerId = uniqueId(player.get(event));
                if (playerId == null) return false;
                double base = ((Double) getBallBonus.invoke(event)).doubleValue();
                double boosted = rules.applyCaptureRate(base, playerId);
                if (boosted == base) return false;
                setBallBonus.invoke(event, Double.valueOf(boosted));
                return true;
            }
        };
    }

    // ---------------------------------------------------------------- breeding progress

    private Handler resolveBreedingSpeed() throws Exception {
        Class<?> eventClass = load("api.events.BreedEvent$BreedingTicks");
        Field owner = eventClass.getField("owner");
        if (owner.getType() != UUID.class) {
            throw new NoSuchFieldException("BreedEvent.owner is not a UUID");
        }
        Method getTicks = eventClass.getMethod("getBreedingTicks");
        Method setTicks = eventClass.getMethod("setBreedingTicks", int.class);
        return new Handler() {
            @Override
            public boolean apply(Object event) throws Exception {
                Object playerId = owner.get(event);
                if (!(playerId instanceof UUID)) return false;
                int base = ((Integer) getTicks.invoke(event)).intValue();
                int shortened = rules.applyBreedingDelay(base, (UUID) playerId);
                if (shortened == base) return false;
                setTicks.invoke(event, Integer.valueOf(shortened));
                return true;
            }
        };
    }

    // ---------------------------------------------------------------- move skill cooldown

    private Handler resolveMoveSkillCooldown() throws Exception {
        Class<?> eventClass = load("api.events.moveskills.MoveSkillCooldownEvent");
        Field pixelmon = eventClass.getField("pixelmon");
        Method getPokemonData = pixelmon.getType().getMethod("getPokemonData");
        Method getOwner = getPokemonData.getReturnType().getMethod("getOwnerPlayerUUID");
        if (getOwner.getReturnType() != UUID.class) {
            throw new NoSuchMethodException("Pokemon.getOwnerPlayerUUID does not return a UUID");
        }
        Field cooldown = eventClass.getField("cooldownTicks");
        if (cooldown.getType() != int.class) {
            throw new NoSuchFieldException("MoveSkillCooldownEvent.cooldownTicks is not an int");
        }
        return new Handler() {
            @Override
            public boolean apply(Object event) throws Exception {
                Object entity = pixelmon.get(event);
                if (entity == null) return false;
                Object pokemon = getPokemonData.invoke(entity);
                if (pokemon == null) return false;
                UUID playerId = (UUID) getOwner.invoke(pokemon);
                if (playerId == null) return false;
                int base = cooldown.getInt(event);
                int shortened = rules.applyMoveSkillCooldown(base, playerId);
                if (shortened == base) return false;
                cooldown.setInt(event, shortened);
                return true;
            }
        };
    }

    // ---------------------------------------------------------------- supplemental hooks

    private Handler resolveExtraEvs() throws Exception {
        final PixelmonWelfareHandlers.Hook hook = PixelmonWelfareHandlers.extraEvs(rules);
        return new Handler() {
            @Override
            public boolean apply(Object event) throws Exception {
                return hook.apply(event);
            }
        };
    }

    private Handler resolveEggHatching() throws Exception {
        final PixelmonWelfareHandlers.Hook hook = PixelmonWelfareHandlers.eggHatching(rules);
        return new Handler() {
            @Override
            public boolean apply(Object event) throws Exception {
                return hook.apply(event);
            }
        };
    }

    // ---------------------------------------------------------------- shared helpers

    private static Class<?> load(String suffix) throws ClassNotFoundException {
        return Class.forName(PACKAGE + suffix, false, PixelmonNativeAdapter.class.getClassLoader());
    }

    private static Object enumConstant(Class<?> type, String name) throws NoSuchFieldException {
        if (!type.isEnum()) throw new NoSuchFieldException(type.getName() + " is not an enum");
        for (Object constant : type.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(name)) return constant;
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    /** UUID of a native player or of a UUID value; null for anything else (wild Pokemon, null). */
    static UUID uniqueId(Object player) {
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

    private static String describe(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return root.getClass().getSimpleName() + ": " + String.valueOf(root.getMessage());
    }

    boolean handle(PixelmonFeature feature, Object event) throws Exception {
        PixelmonMoveSkillCooldown current = moveSkill;
        if (feature == PixelmonFeature.MOVE_SKILL_COOLDOWN && current != null) {
            // The chain shares the once-per-event guard, so a cooldown event that went through
            // the handler is never shortened a second time when it also reaches the bus.
            return current.handleCooldownEvent(event);
        }
        Handler handler = handlers.get(feature);
        return handler != null && handler.apply(event);
    }

    void close() {
        PixelmonMoveSkillCooldown current = moveSkill;
        moveSkill = null;
        if (current != null) current.close();
        moveSkillDiagnostic = "closed";
        handlers.clear();
    }

    /** One verified native event transformation. */
    private interface Handler {
        boolean apply(Object event) throws Exception;
    }
}

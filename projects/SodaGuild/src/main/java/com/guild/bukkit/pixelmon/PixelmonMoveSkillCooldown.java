package com.guild.bukkit.pixelmon;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Keeps the guild move skill cooldown rule working when another mod takes over Pixelmon's
 * cooldown callback.
 *
 * <p>{@code MoveSkill.onUsed} posts {@code UseMoveSkillEvent} and then hands the
 * {@code MoveSkillCooldownEvent} to {@code UseMoveSkillEvent.handler} when a mod installed one
 * through {@code onCooldown(Consumer)} instead of posting it on {@code Pixelmon.EVENT_BUS}. The
 * late observer (see {@link PixelmonForgeObserver}) wraps that handler: the original callback
 * runs first, once and unchanged, and the guild rule is applied afterwards only when the
 * callback returned normally, the cooldown event is not cancelled and the caller is the server
 * thread. Every cooldown event is processed at most once, so a callback that re-posts the same
 * event never receives the bonus twice.</p>
 */
final class PixelmonMoveSkillCooldown {

    /** Applies the guild rule to one native cooldown event; true when the value changed. */
    interface Rule {
        boolean apply(Object cooldownEvent) throws Exception;
    }

    /** Callback of the native late observer; receives every event of the observed bus. */
    interface EventSink {
        void accept(Object nativeEvent);
    }

    /** Registration port of the late observer; the production implementation is reflection only. */
    interface LateObserver {
        void install(Object useEvent, EventSink sink) throws Exception;

        void uninstall();
    }

    private static final Runnable NO_OP = new Runnable() {
        @Override
        public void run() {
        }
    };

    private final Class<?> useEventClass;
    private final Class<?> cooldownEventClass;
    private final Field handlerField;
    private final Method useCanceled;
    private final Method cooldownCanceled;
    private final BooleanSupplier primaryThread;
    private final BooleanSupplier featureActive;
    private final Rule rule;
    private final LateObserver observer;
    /** Events observed on the Bukkit side and waiting for their Forge dispatch. */
    private final Map<Object, Runnable> armed =
            Collections.synchronizedMap(new WeakHashMap<Object, Runnable>());
    /** Cooldown events this rule already saw, so one event is never shortened twice. */
    private final Set<Object> handled = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<Object, Boolean>()));

    private volatile boolean installAttempted;
    private volatile boolean installed;
    private volatile boolean closed;
    private volatile String diagnostic = "late observer not installed";

    PixelmonMoveSkillCooldown(Class<?> useEventClass, Class<?> cooldownEventClass,
                              BooleanSupplier primaryThread, BooleanSupplier featureActive,
                              Rule rule, LateObserver observer) throws Exception {
        if (useEventClass == null) throw new NullPointerException("useEventClass");
        if (cooldownEventClass == null) throw new NullPointerException("cooldownEventClass");
        if (primaryThread == null) throw new NullPointerException("primaryThread");
        if (featureActive == null) throw new NullPointerException("featureActive");
        if (rule == null) throw new NullPointerException("rule");
        if (observer == null) throw new NullPointerException("observer");
        Field handler = useEventClass.getField("handler");
        if (handler.getType() != Consumer.class) {
            throw new NoSuchFieldException("UseMoveSkillEvent.handler is not a Consumer");
        }
        this.useEventClass = useEventClass;
        this.cooldownEventClass = cooldownEventClass;
        this.handlerField = handler;
        // isCanceled() is inherited from the Forge Event base, so it is resolved per class; the
        // cooldown event keeps the check optional so a minimal event type stays usable.
        this.useCanceled = canceledAccessor(useEventClass, true);
        this.cooldownCanceled = canceledAccessor(cooldownEventClass, false);
        this.primaryThread = primaryThread;
        this.featureActive = featureActive;
        this.rule = rule;
        this.observer = observer;
    }

    private static Method canceledAccessor(Class<?> eventClass, boolean required)
            throws NoSuchMethodException {
        Method canceled;
        try {
            canceled = eventClass.getMethod("isCanceled");
        } catch (NoSuchMethodException missing) {
            if (required) throw new NoSuchMethodException(eventClass.getName() + ".isCanceled()");
            return null;
        }
        if (canceled.getReturnType() != boolean.class) {
            if (required) throw new NoSuchMethodException(eventClass.getName() + ".isCanceled() is not a boolean");
            return null;
        }
        return canceled;
    }

    /**
     * Entry point for every native {@code UseMoveSkillEvent} the listener saw on the server
     * thread: installs the late observer once and arms this event for it.
     */
    void observe(Object raw, Runnable onApplied) {
        if (closed || raw == null || raw.getClass() != useEventClass) return;
        if (!featureActive.getAsBoolean()) return;
        install(raw);
        if (!installed) return;
        armed.put(raw, onApplied == null ? NO_OP : onApplied);
    }

    /** Runs the guild rule on one native cooldown event, at most once per event instance. */
    boolean handleCooldownEvent(Object cooldownEvent) throws Exception {
        if (closed || cooldownEvent == null || cooldownEvent.getClass() != cooldownEventClass) return false;
        if (!primaryThread.getAsBoolean() || !featureActive.getAsBoolean()) return false;
        if (canceled(cooldownCanceled, cooldownEvent)) return false;
        if (!handled.add(cooldownEvent)) return false;
        return rule.apply(cooldownEvent);
    }

    /** State of the late observer, including any registration failure. */
    String getDiagnostic() {
        return diagnostic;
    }

    boolean isInstalled() {
        return installed;
    }

    /** Removes the late observer; safe to call twice and after a failed registration. */
    void close() {
        if (closed) return;
        closed = true;
        armed.clear();
        handled.clear();
        if (!installed) return;
        installed = false;
        try {
            observer.uninstall();
            diagnostic = "late observer removed";
        } catch (Throwable error) {
            diagnostic = "late observer removal failed: " + describe(error);
        }
    }

    private void install(Object raw) {
        if (installAttempted) return;
        installAttempted = true;
        try {
            observer.install(raw, new EventSink() {
                @Override
                public void accept(Object nativeEvent) {
                    onNativeEvent(nativeEvent);
                }
            });
            installed = true;
            diagnostic = "late observer installed";
        } catch (Throwable error) {
            diagnostic = "late observer unavailable: " + describe(error);
        }
    }

    /**
     * Invoked by the late observer for every event of the observed bus. Only an armed
     * {@code UseMoveSkillEvent} is touched; every other event returns immediately.
     */
    private void onNativeEvent(Object event) {
        try {
            if (closed || event == null || event.getClass() != useEventClass) return;
            Runnable onApplied = armed.remove(event);
            if (onApplied == null) return;
            if (!primaryThread.getAsBoolean() || !featureActive.getAsBoolean()) return;
            if (canceled(useCanceled, event)) return;
            Object handler = handlerField.get(event);
            if (!(handler instanceof Consumer) || handler instanceof Chained) return;
            handlerField.set(event, new Chained((Consumer<?>) handler, onApplied));
        } catch (Throwable error) {
            record("late observer failed: " + describe(error));
        }
    }

    private static boolean canceled(Method accessor, Object event) {
        if (accessor == null) return false;
        try {
            return Boolean.TRUE.equals(accessor.invoke(event));
        } catch (Throwable error) {
            // An unreadable cancellation state is treated as cancelled: never interfere then.
            return true;
        }
    }

    private void record(String text) {
        diagnostic = text;
    }

    /**
     * Handler replacement: the mod callback runs first and unchanged, then the guild rule is
     * applied to whatever the callback left in the cooldown event.
     */
    private final class Chained implements Consumer<Object> {

        private final Consumer<?> original;
        private final Runnable onApplied;

        Chained(Consumer<?> original, Runnable onApplied) {
            this.original = original;
            this.onApplied = onApplied;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void accept(Object cooldownEvent) {
            Consumer<Object> callback = (Consumer<Object>) original;
            callback.accept(cooldownEvent);
            try {
                if (handleCooldownEvent(cooldownEvent)) onApplied.run();
            } catch (Throwable error) {
                record("cooldown chain failed: " + describe(error));
            }
        }
    }

    private static String describe(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return root.getClass().getSimpleName() + ": " + String.valueOf(root.getMessage());
    }
}

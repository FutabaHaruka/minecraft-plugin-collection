package com.guild.bukkit.pixelmon;

import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.Listener;
import org.bukkit.plugin.EventExecutor;

import java.lang.reflect.Method;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bukkit side of the optional Pixelmon integration.
 *
 * <p>The listener is registered with a plain {@link EventExecutor} against the runtime
 * {@code catserver.api.bukkit.event.ForgeEvent} class, so the plugin never links against a
 * CatServer or Forge type and needs no extra dependency. Every native event is handed to
 * {@link PixelmonNativeAdapter}, which inspects it by class name; this listener only counts,
 * guards the thread and swallows failures so a misbehaving integration cannot break
 * Pixelmon's own event dispatch.</p>
 *
 * <p>Once closed the listener is inert even if the plugin manager still holds a reference.</p>
 */
public final class PixelmonForgeListener implements Listener, EventExecutor {

    private final PixelmonNativeAdapter adapter;
    private final Method getForgeEvent;
    private final Method isCanceled;
    private final AtomicLong wrapperEvents = new AtomicLong();
    private final AtomicLong appliedEvents = new AtomicLong();
    private final AtomicLong offThreadEvents = new AtomicLong();
    private final AtomicLong canceledEvents = new AtomicLong();
    private final AtomicLong callbackErrors = new AtomicLong();
    private final Map<PixelmonFeature, AtomicLong> perFeature =
            new EnumMap<PixelmonFeature, AtomicLong>(PixelmonFeature.class);
    private volatile String lastEvent = "never";
    private volatile String lastError = "none";
    private volatile boolean closed;

    PixelmonForgeListener(PixelmonNativeAdapter adapter, Class<? extends Event> wrapperClass) throws Exception {
        if (adapter == null) throw new NullPointerException("adapter");
        this.adapter = adapter;
        this.getForgeEvent = wrapperClass.getMethod("getForgeEvent");
        this.isCanceled = findIsCanceled(getForgeEvent.getReturnType());
        for (PixelmonFeature feature : PixelmonFeature.values()) {
            perFeature.put(feature, new AtomicLong());
        }
    }

    /** Forge's {@code Event#isCanceled()} exists on every cancellable event in 1.12.2. */
    private static Method findIsCanceled(Class<?> forgeEventClass) {
        try {
            Method method = forgeEventClass.getMethod("isCanceled");
            return method.getReturnType() == boolean.class ? method : null;
        } catch (NoSuchMethodException missing) {
            return null;
        }
    }

    @Override
    public void execute(Listener listener, Event event) throws EventException {
        onForgeEvent(event);
    }

    void onForgeEvent(Object wrapper) {
        if (closed || wrapper == null) return;
        wrapperEvents.incrementAndGet();
        final Object raw;
        try {
            raw = getForgeEvent.invoke(wrapper);
        } catch (Throwable error) {
            record(error);
            return;
        }
        if (raw == null) return;
        try {
            PixelmonFeature feature = PixelmonFeature.of(raw.getClass());
            if (feature == null) return;
            lastEvent = raw.getClass().getName();
            // A native event another plugin already cancelled is left exactly as it is.
            if (isCanceled != null && Boolean.TRUE.equals(isCanceled.invoke(raw))) {
                canceledEvents.incrementAndGet();
                return;
            }
            // Gameplay writes stay on the server thread; a foreign thread is skipped, never queued.
            if (!adapter.isPrimaryThread()) {
                offThreadEvents.incrementAndGet();
                return;
            }
            if (adapter.handle(feature, raw)) {
                appliedEvents.incrementAndGet();
                perFeature.get(feature).incrementAndGet();
            }
        } catch (Throwable error) {
            record(error);
        }
    }

    private void record(Throwable error) {
        callbackErrors.incrementAndGet();
        lastError = error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage());
    }

    void close() {
        closed = true;
        adapter.close();
    }

    boolean isClosed() { return closed; }

    long getWrapperEvents() { return wrapperEvents.get(); }
    long getAppliedEvents() { return appliedEvents.get(); }
    long getOffThreadEvents() { return offThreadEvents.get(); }
    long getCanceledEvents() { return canceledEvents.get(); }
    long getCallbackErrors() { return callbackErrors.get(); }
    String getLastEvent() { return lastEvent; }
    String getLastError() { return lastError; }

    long getApplied(PixelmonFeature feature) {
        AtomicLong counter = feature == null ? null : perFeature.get(feature);
        return counter == null ? 0L : counter.get();
    }
}

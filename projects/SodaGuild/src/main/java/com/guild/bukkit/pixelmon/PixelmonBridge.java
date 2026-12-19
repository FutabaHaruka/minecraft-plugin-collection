package com.guild.bukkit.pixelmon;

import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

/**
 * Starts and stops the optional Pixelmon integration without ever loading a Pixelmon or
 * Forge class on the plugin's own class path.
 *
 * <p>Detection is class-name based through the plugin class loader, so the plugin jar keeps
 * working unchanged on a server without Pixelmon or without the CatServer bridge.</p>
 */
final class PixelmonBridge {

    enum Result {
        STARTED, PARTIAL, NO_PIXELMON, NO_BRIDGE, INCOMPATIBLE;

        String describe() {
            switch (this) {
                case STARTED: return "active";
                case PARTIAL: return "active with skipped features";
                case NO_PIXELMON: return "Pixelmon not installed";
                case NO_BRIDGE: return "no CatServer ForgeEvent bridge";
                default: return "incompatible Pixelmon runtime";
            }
        }
    }

    private static final String PIXELMON_CLASS = "com.pixelmonmod.pixelmon.Pixelmon";
    private static final String VERSION_FIELD = "VERSION";
    private static final String SUPPORTED_VERSION = "8.4.2";
    private static final String FORGE_EVENT_CLASS = "catserver.api.bukkit.event.ForgeEvent";

    private final Plugin plugin;
    private final Logger logger;
    private final PixelmonBuffRules rules;
    private final BooleanSupplier primaryThread;
    private final ClassLoader loader;

    private PixelmonForgeListener listener;
    private PixelmonNativeAdapter adapter;
    private final AtomicLong registrationFailures = new AtomicLong();

    PixelmonBridge(Plugin plugin, Logger logger, PixelmonBuffRules rules, BooleanSupplier primaryThread) {
        this.plugin = plugin;
        this.logger = logger;
        this.rules = rules;
        this.primaryThread = primaryThread;
        this.loader = plugin.getClass().getClassLoader();
    }

    Result start() {
        if (!classPresent(PIXELMON_CLASS) || !classPresent(FORGE_EVENT_CLASS)) {
            return classPresent(PIXELMON_CLASS) ? Result.NO_BRIDGE : Result.NO_PIXELMON;
        }
        String version = pixelmonVersion();
        if (!SUPPORTED_VERSION.equals(version)) {
            logger.warning("SodaGuild Pixelmon features are verified for Pixelmon " + SUPPORTED_VERSION
                    + " only; detected version " + (version == null ? "unknown" : version) + ", features stay off");
            return Result.INCOMPATIBLE;
        }

        adapter = new PixelmonNativeAdapter(rules, primaryThread);
        adapter.prepare();
        boolean anyActive = false;
        for (PixelmonFeature feature : PixelmonFeature.values()) {
            if (adapter.isActive(feature)) {
                anyActive = true;
                break;
            }
        }
        if (!anyActive) {
            return Result.INCOMPATIBLE;
        }

        try {
            Class<? extends org.bukkit.event.Event> wrapper = wrapperClass();
            listener = new PixelmonForgeListener(adapter, wrapper);
            // Reflection based registration: no CatServer or Forge type is linked at load time.
            Method registerEvent = plugin.getServer().getPluginManager().getClass().getMethod("registerEvent",
                    Class.class, org.bukkit.event.Listener.class, org.bukkit.event.EventPriority.class,
                    org.bukkit.plugin.EventExecutor.class, Plugin.class, boolean.class);
            registerEvent.invoke(plugin.getServer().getPluginManager(), wrapper, listener,
                    org.bukkit.event.EventPriority.LOW, listener, plugin, Boolean.TRUE);
        } catch (Throwable error) {
            close();
            logger.warning("SodaGuild could not register the Pixelmon ForgeEvent listener: " + error);
            return Result.INCOMPATIBLE;
        }
        if (!isRegistered(listener)) {
            close();
            registrationFailures.incrementAndGet();
            return Result.INCOMPATIBLE;
        }
        return adapter.getSkipped().isEmpty() ? Result.STARTED : Result.PARTIAL;
    }

    /** The runtime Bukkit view of a Forge event; the only type taken from the server. */
    private Class<? extends org.bukkit.event.Event> wrapperClass() throws ClassNotFoundException {
        return Class.forName(FORGE_EVENT_CLASS, false, loader).asSubclass(org.bukkit.event.Event.class);
    }

    /** Version reported by the running Pixelmon build, or null when it cannot be read. */
    private String pixelmonVersion() {
        try {
            Class<?> pixelmon = Class.forName(PIXELMON_CLASS, false, loader);
            Object value = pixelmon.getField(VERSION_FIELD).get(null);
            return value instanceof String ? (String) value : null;
        } catch (Throwable error) {
            return null;
        }
    }

    private boolean classPresent(String name) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (Throwable missing) {
            return false;
        }
    }

    /**
     * Confirms the plugin manager really accepted our listener. A rejected registration would
     * otherwise leave the integration silently dead while reporting success.
     */
    private boolean isRegistered(PixelmonForgeListener candidate) {
        try {
            Class<?> wrapper = Class.forName(FORGE_EVENT_CLASS, false, loader);
            Object handlerList = wrapper.getMethod("getHandlerList").invoke(null);
            Object registered = handlerList.getClass().getMethod("getRegisteredListeners").invoke(handlerList);
            if (registered == null || !registered.getClass().isArray()) return false;
            int length = java.lang.reflect.Array.getLength(registered);
            for (int index = 0; index < length; index++) {
                Object entry = java.lang.reflect.Array.get(registered, index);
                Method getPlugin = entry.getClass().getMethod("getPlugin");
                if (getPlugin.invoke(entry) == plugin) return true;
            }
            return false;
        } catch (Throwable error) {
            // Verification is best effort; the registration itself already succeeded.
            return true;
        }
    }

    String describe() {
        PixelmonNativeAdapter current = adapter;
        if (current == null) return "inactive";
        StringBuilder text = new StringBuilder();
        for (PixelmonFeature feature : PixelmonFeature.values()) {
            if (text.length() > 0) text.append(',');
            text.append(feature.setting().key()).append('=').append(current.isActive(feature) ? "on" : "off");
        }
        text.append("; rules: ").append(rules.describe());
        return text.toString();
    }

    String describeSkipped() {
        PixelmonNativeAdapter current = adapter;
        return current == null || current.getSkipped().isEmpty()
                ? "none" : current.getSkipped().values().toString();
    }

    /** Live counter view of the registered listener, or null when none is held. */
    PixelmonForgeListener getListener() {
        return listener;
    }

    /** True when the adapter reports the feature resolved and able to change events. */
    boolean isFeatureActive(PixelmonFeature feature) {
        PixelmonNativeAdapter current = adapter;
        return current != null && current.isActive(feature);
    }

    /** Short state of the move skill late observer, or "none" when no adapter is held. */
    String getMoveSkillDiagnostics() {
        PixelmonNativeAdapter current = adapter;
        return current == null ? "none" : current.getMoveSkillDiagnostics();
    }

    void close() {
        PixelmonForgeListener current = listener;
        listener = null;
        if (current != null) {
            try {
                HandlerList.unregisterAll(current);
            } catch (Throwable ignored) {
                // Shutdown must not fail because a handler list is already gone.
            }
            try {
                current.close();
            } catch (Throwable ignored) {
                // Nothing left to release.
            }
        }
        if (adapter != null) {
            adapter.close();
            adapter = null;
        }
    }

    long getRegistrationFailures() { return registrationFailures.get(); }
}

package com.guild.bukkit.pixelmon;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Owns the optional Pixelmon integration for one plugin instance.
 *
 * <p>The integration is fail-closed in three layers:</p>
 * <ol>
 *   <li>No Pixelmon or no CatServer Bukkit-ForgeEvent bridge: nothing is registered and the
 *       rest of the plugin behaves exactly as before.</li>
 *   <li>Bridge present but the runtime API does not match the verified 8.4.2 layout: the
 *       integration is never enabled.</li>
 *   <li>The capture combo feature needs a second, narrow verification of the native
 *       {@code CaptureCombo} class and {@code CatchComboEvent.ComboIncrement} event. When
 *       that fails only this feature is dropped, with one diagnostic.</li>
 * </ol>
 *
 * <p>All reflection lives in {@link PixelmonBridge}; this class only handles lifecycle.</p>
 */
public final class PixelmonBuffs {

    private final Plugin plugin;
    private final Logger logger;
    private final ToIntFunction<UUID> guildLevel;
    private final BooleanSupplier primaryThread;

    private PixelmonBuffSettings settings = PixelmonBuffSettings.disabled();
    private PixelmonBuffRules rules;
    private PixelmonBridge bridge;
    private String status = "not started";

    public PixelmonBuffs(Plugin plugin, ToIntFunction<UUID> guildLevel, BooleanSupplier primaryThread) {
        if (plugin == null) throw new NullPointerException("plugin");
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.guildLevel = guildLevel;
        this.primaryThread = primaryThread == null ? new BooleanSupplier() {
            @Override
            public boolean getAsBoolean() { return Bukkit.isPrimaryThread(); }
        } : primaryThread;
        this.rules = new PixelmonBuffRules(this.settings, guildLevel);
    }

    /** Current immutable rules; never null, always the last accepted configuration. */
    public PixelmonBuffRules getRules() { return rules; }

    /** Human readable reason for the current state, used by status output. */
    public String getStatus() { return status; }

    /**
     * Applies a configuration. A null argument, or one with every feature off, unloads the
     * bridge. A rejected configuration leaves the previous one in place.
     */
    public synchronized void reload(PixelmonBuffSettings newSettings) {
        PixelmonBuffSettings effective = newSettings == null ? PixelmonBuffSettings.disabled() : newSettings;
        this.settings = effective;
        this.rules = new PixelmonBuffRules(effective, guildLevel);
        closeBridge();
        if (!effective.hasActiveFeature()) {
            status = "disabled by configuration";
            return;
        }
        PixelmonBridge candidate = null;
        try {
            candidate = new PixelmonBridge(plugin, logger, rules, primaryThread);
            PixelmonBridge.Result result = candidate.start();
            if (result == PixelmonBridge.Result.STARTED || result == PixelmonBridge.Result.PARTIAL) {
                bridge = candidate;
                status = candidate.describe();
                if (result == PixelmonBridge.Result.PARTIAL) {
                    // One diagnostic per rejected feature; the feature stays off until reload.
                    logger.warning("SodaGuild Pixelmon bridge active without: " + candidate.describeSkipped());
                } else {
                    logger.info("SodaGuild Pixelmon bridge active: " + candidate.describe());
                }
            } else {
                status = result.describe();
                candidate.close();
            }
        } catch (Throwable error) {
            if (candidate != null) candidate.close();
            status = "bridge failure: " + error.getClass().getSimpleName() + ": " + error.getMessage();
            logger.log(Level.WARNING, "SodaGuild Pixelmon bridge failed to start; Pixelmon features stay off", error);
        }
    }

    /** Unregisters every listener and releases all native references. Safe to call twice. */
    public synchronized void close() {
        closeBridge();
        status = "closed";
    }

    private void closeBridge() {
        PixelmonBridge current = bridge;
        bridge = null;
        if (current != null) {
            try {
                current.close();
            } catch (Throwable error) {
                logger.log(Level.WARNING, "SodaGuild Pixelmon bridge failed to unregister cleanly", error);
            }
        }
    }

    /** True when the Bukkit-ForgeEvent bridge is currently registered. */
    public synchronized boolean isActive() {
        return bridge != null;
    }
}

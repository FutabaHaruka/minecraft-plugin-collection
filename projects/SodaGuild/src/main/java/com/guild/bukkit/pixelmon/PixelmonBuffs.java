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
    /** Last load failure summary, kept apart from the live status for diagnostics. */
    private String lastError = "none";
    /** Cap for a diagnostic error message, so a stack message cannot flood one line. */
    private static final int MAX_ERROR_LENGTH = 160;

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
     * bridge. A configuration the bridge rejects never reports active; a broken listener
     * registration is also reported as a failure instead of as plain "incompatible".
     */
    public synchronized void reload(PixelmonBuffSettings newSettings) {
        PixelmonBuffSettings effective = newSettings == null ? PixelmonBuffSettings.disabled() : newSettings;
        this.settings = effective;
        this.rules = new PixelmonBuffRules(effective, guildLevel);
        closeBridge();
        lastError = "none";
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
                if (result == PixelmonBridge.Result.INCOMPATIBLE && candidate.getRegistrationFailures() > 0L) {
                    // A rejected listener registration is a failure, never a quiet "incompatible".
                    status = "bridge failure: listener registration failed";
                    lastError = "listener registration failed";
                    logger.warning("SodaGuild Pixelmon bridge could not register its listener; Pixelmon features stay off");
                } else if (result == PixelmonBridge.Result.INCOMPATIBLE) {
                    lastError = clean("incompatible: " + candidate.describeSkipped());
                }
                candidate.close();
            }
        } catch (Throwable error) {
            if (candidate != null) candidate.close();
            lastError = clean(error.getClass().getSimpleName() + ": " + error.getMessage());
            status = "bridge failure: " + lastError;
            logger.log(Level.WARNING, "SodaGuild Pixelmon bridge failed to start; Pixelmon features stay off", error);
        }
    }

    /** Unregisters every listener and releases all native references. Safe to call twice. */
    public synchronized void close() {
        closeBridge();
        status = "closed";
        lastError = "none";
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

    /**
     * One line report for operators: the real state of the bridge, each feature's
     * switched and resolved state with its cumulative hit count, async-thread skips,
     * error counters and the last hit or safe error summary. Never throws, and never
     * reports a feature as on when the bridge failed to start or was not registered.
     */
    public synchronized String diagnostics() {
        StringBuilder text = new StringBuilder("state=");
        boolean active = isActive();
        text.append(active ? "active" : "inactive");
        text.append("; status=").append(clean(status));
        if (!"none".equals(lastError)) text.append("; lastError=").append(lastError);
        PixelmonBridge current = bridge;
        PixelmonForgeListener listener = current == null ? null : current.getListener();
        text.append("; features=");
        for (PixelmonFeature feature : PixelmonFeature.values()) {
            // "on" only for a feature the adapter really resolved on the live bridge.
            boolean resolved = active && current.isFeatureActive(feature);
            text.append(feature.setting().key()).append('=')
                    .append(resolved ? "on" : "off")
                    .append('(').append(listener == null ? 0L : listener.getApplied(feature)).append(") ");
            if (feature == PixelmonFeature.MOVE_SKILL_COOLDOWN && resolved) {
                // Short, filtered state of the late observer the cooldown chain depends on.
                text.append("[late=").append(moveSkillState(current.getMoveSkillDiagnostics())).append("] ");
            }
        }
        if (listener == null) {
            text.append("; events=0 offThreadSkipped=0 errors=0 lastEvent=none");
        } else {
            text.append("; events=").append(listener.getWrapperEvents())
                    .append(" applied=").append(listener.getAppliedEvents())
                    .append(" offThreadSkipped=").append(listener.getOffThreadEvents())
                    .append(" canceled=").append(listener.getCanceledEvents())
                    .append(" errors=").append(listener.getCallbackErrors())
                    .append("; lastEvent=").append(clean(listener.getLastEvent()))
                    .append("; lastHitError=").append(clean(listener.getLastError()));
        }
        return text.toString();
    }

    /**
     * Condenses the adapter's late observer message to a few known states, so a native
     * exception text or class name never ends up in the operator-facing report.
     */
    private static String moveSkillState(String raw) {
        if (raw == null) return "unknown";
        String value = raw.toLowerCase();
        if (value.contains("awaiting first use")) return "awaiting";
        if (value.contains("installed")) return "installed";
        if (value.contains("removed")) return "removed";
        if (value.contains("closed")) return "closed";
        if (value.contains("inactive")) return "inactive";
        if (value.contains("unavailable") || value.contains("failed")) return "unavailable";
        if (value.contains("not prepared") || value.contains("not installed")) return "not installed";
        return "other";
    }

    /** Keeps a diagnostic value on one line and short enough for chat or console. */
    private static String clean(String value) {
        if (value == null) return "none";
        String oneLine = value.replace('\r', ' ').replace('\n', ' ').trim();
        if (oneLine.length() > MAX_ERROR_LENGTH) {
            oneLine = oneLine.substring(0, MAX_ERROR_LENGTH - 3) + "...";
        }
        return oneLine;
    }
}

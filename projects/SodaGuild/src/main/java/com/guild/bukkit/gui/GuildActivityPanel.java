package com.guild.bukkit.gui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Read-only view of the guild online-reward module for the player panel.
 *
 * <p>The player panel must show today's settled tiers, the next tier deadline and
 * both granted and still-pending reward items. That module owns its own ledger and
 * writer, so the panel only reads an immutable snapshot here; a missing module is
 * represented by a {@code null} provider and the page then explains that the
 * feature is disabled instead of failing.</p>
 *
 * <p>Every method is called on the Bukkit primary thread.</p>
 */
public interface GuildActivityPanel {
    /** Immutable page content for one viewer in one guild. */
    final class Snapshot {
        private final boolean enabled;
        private final String reason;
        private final String timezone;
        private final int tierMinutes;
        private final int dailyTiers;
        private final int settledTiersToday;
        private final long onlineSecondsToday;
        private final long secondsToNextTier;
        private final List<String> granted;
        private final List<String> pending;

        public Snapshot(boolean enabled, String reason, String timezone, int tierMinutes, int dailyTiers,
                        int settledTiersToday, long onlineSecondsToday, long secondsToNextTier,
                        List<String> granted, List<String> pending) {
            this.enabled = enabled;
            this.reason = reason;
            this.timezone = timezone;
            this.tierMinutes = tierMinutes;
            this.dailyTiers = dailyTiers;
            this.settledTiersToday = settledTiersToday;
            this.onlineSecondsToday = onlineSecondsToday;
            this.secondsToNextTier = secondsToNextTier;
            this.granted = Collections.unmodifiableList(new ArrayList<String>(
                    granted == null ? Collections.<String>emptyList() : granted));
            this.pending = Collections.unmodifiableList(new ArrayList<String>(
                    pending == null ? Collections.<String>emptyList() : pending));
        }

        /** Snapshot for an unavailable module; {@code reason} explains why. */
        public static Snapshot unavailable(String reason) {
            return new Snapshot(false, reason, "", 0, 0, 0, 0L, -1L,
                    Collections.<String>emptyList(), Collections.<String>emptyList());
        }

        public boolean isEnabled() { return enabled; }
        public String getReason() { return reason; }
        public String getTimezone() { return timezone; }
        public int getTierMinutes() { return tierMinutes; }
        public int getDailyTiers() { return dailyTiers; }
        public int getSettledTiersToday() { return settledTiersToday; }
        public long getOnlineSecondsToday() { return onlineSecondsToday; }
        /** Seconds until the next tier, or a negative value when today's limit is reached. */
        public long getSecondsToNextTier() { return secondsToNextTier; }
        public List<String> getGranted() { return granted; }
        public List<String> getPending() { return pending; }
    }

    /** Snapshot for one viewer; must never return {@code null}. */
    Snapshot snapshot(long guildId, UUID viewerId);

    /**
     * Loads the detailed reward lines, which live in the activity ledger and are
     * therefore asynchronous. The default implementation simply re-delivers the
     * synchronous snapshot, so a provider without a ledger stays correct.
     *
     * <p>{@code completed} may be invoked on any thread; the panel marshals it back
     * to the primary thread and re-renders only while the same page is still open.</p>
     */
    default void load(long guildId, UUID viewerId, Consumer<Snapshot> completed) {
        Snapshot snapshot = snapshot(guildId, viewerId);
        completed.accept(snapshot == null ? Snapshot.unavailable("在线奖励模块未返回数据") : snapshot);
    }
}

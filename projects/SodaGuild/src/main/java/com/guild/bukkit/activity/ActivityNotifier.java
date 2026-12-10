package com.guild.bukkit.activity;

import java.util.UUID;

/**
 * Player-facing feedback for the activity module. Implemented with the plugin's message service by
 * {@code BukkitActivityGlue}; the runtime only decides <em>when</em> a notice is due, so each tier is
 * announced exactly once and the daily limit is announced exactly once.
 */
public interface ActivityNotifier {
    /** One tier has been credited, with the description of every reward it granted. */
    void onTierSettled(UUID playerId, int tier, int tiersPerDay, java.util.List<String> rewards);

    /** The player reached the daily tier limit; time stops counting until the next day. */
    void onDailyLimitReached(UUID playerId, int tiersPerDay);

    /**
     * Some rewards could not be paid out yet. This is the explicit external-state acknowledgement:
     * the player learns that the item is kept pending instead of silently disappearing.
     */
    void onRewardsHeld(UUID playerId, int count, String reason);

    /** A settlement or dispatch needs an administrator; the player is told it will be reconciled. */
    void onRewardsNeedingReconciliation(UUID playerId, String detail);

    /** A notifier that discards every notice. */
    ActivityNotifier NONE = new ActivityNotifier() {
        @Override public void onTierSettled(UUID playerId, int tier, int tiersPerDay, java.util.List<String> rewards) { }

        @Override public void onDailyLimitReached(UUID playerId, int tiersPerDay) { }

        @Override public void onRewardsHeld(UUID playerId, int count, String reason) { }

        @Override public void onRewardsNeedingReconciliation(UUID playerId, String detail) { }
    };
}

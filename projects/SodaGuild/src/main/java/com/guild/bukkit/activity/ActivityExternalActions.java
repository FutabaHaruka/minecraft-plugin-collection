package com.guild.bukkit.activity;

import java.util.UUID;

/**
 * The external side effects a reward item may need. Implemented with Bukkit and Vault by
 * {@code BukkitActivityGlue}; kept separate so the dispatch state machine is testable.
 *
 * <p>Every method reports an explicit answer: {@code false} means "not available / explicitly
 * declined, keep the item pending", while a thrown exception means "the outcome is unknown and the
 * item must not be replayed automatically".
 */
public interface ActivityExternalActions {
    boolean economyAvailable();

    boolean isOnline(UUID playerId);

    String playerName(UUID playerId);

    /** Pays money to a player. Returns {@code false} for an explicit decline. */
    boolean depositMoney(UUID playerId, long amount);

    /** Grants vanilla experience points to an online player. */
    void givePlayerExperience(UUID playerId, int amount);

    /** Runs a console command; {@code false} means the command was not accepted (unknown command). */
    boolean runConsoleCommand(String command);

    /** True when the configured account is online and still holds OP. */
    boolean canRunOperatorCommand(UUID account);

    /** Runs a command as that operator; {@code false} means it was not accepted. */
    boolean runOperatorCommand(UUID account, String command);
}

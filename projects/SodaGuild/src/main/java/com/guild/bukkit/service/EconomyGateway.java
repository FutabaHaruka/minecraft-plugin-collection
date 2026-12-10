package com.guild.bukkit.service;

import java.util.UUID;

/** Optional economy integration. Implement with Vault externally; no economy is assumed. */
public interface EconomyGateway {
    boolean isAvailable();

    String currencyName();

    /** Returns false for a declined debit. An unconfirmed outcome throws. */
    boolean withdraw(UUID playerId, long amount);

    /** Returns false for a declined credit. An unconfirmed outcome throws. */
    boolean deposit(UUID playerId, long amount);
}

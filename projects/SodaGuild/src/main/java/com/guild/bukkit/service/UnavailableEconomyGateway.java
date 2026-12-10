package com.guild.bukkit.service;

import java.util.UUID;

/** Explicit fallback: bank commands report that Vault/economy is not configured. */
public final class UnavailableEconomyGateway implements EconomyGateway {
    @Override
    public boolean isAvailable() {
        return false;
    }

    @Override
    public String currencyName() {
        return "currency";
    }

    @Override
    public boolean withdraw(UUID playerId, long amount) {
        return false;
    }

    @Override
    public boolean deposit(UUID playerId, long amount) {
        return false;
    }
}

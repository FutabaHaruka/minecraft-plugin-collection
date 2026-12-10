package com.guild.bukkit.service;

import com.guild.core.Guild;
import com.guild.core.GuildId;

import java.util.List;

/** Persistence seam; production persistence adapters can implement this directly. */
public interface GuildRepository extends GuildStorage {
    List<Guild> loadAll() throws Exception;

    /** Returns a stored snapshot whose ID is assigned by the backing repository. */
    Guild create(Guild guild) throws Exception;

    /** Updates the guild snapshot. Bank balances are written through {@link #applyBankChange}. */
    void save(Guild guild) throws Exception;

    /** Performs the database's normalized-name reservation before the cache is changed. */
    void rename(GuildId guildId, com.guild.core.GuildName name) throws Exception;

    void delete(GuildId guildId) throws Exception;

    /** Applies a bank change and appends an immutable ledger entry in the same transaction. */
    long applyBankChange(GuildId guildId, long amount, java.util.UUID actorId, String reason) throws Exception;

    /**
     * Atomically adds guild and per-member contribution experience and returns the
     * resulting aggregate snapshot. Every map key is a member UUID and is scoped
     * by {@code guildId}; callers must never use a mutable display name here.
     */
    Guild addExperience(GuildId guildId, java.util.Map<java.util.UUID, Long> contributions) throws Exception;
}

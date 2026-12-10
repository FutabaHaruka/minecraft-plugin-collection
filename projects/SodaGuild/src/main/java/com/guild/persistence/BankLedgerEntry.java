package com.guild.persistence;

import com.guild.core.GuildId;
import java.time.Instant;
import java.util.UUID;

/** Immutable audit record for a guild-bank balance change. */
public final class BankLedgerEntry {
    private final long entryId;
    private final GuildId guildId;
    private final UUID actorId;
    private final long amount;
    private final long balanceAfter;
    private final String reason;
    private final Instant createdAt;

    public BankLedgerEntry(long entryId, GuildId guildId, UUID actorId, long amount, long balanceAfter, String reason, Instant createdAt) {
        if (guildId == null || createdAt == null) { throw new NullPointerException(guildId == null ? "guildId" : "createdAt"); }
        this.entryId = entryId;
        this.guildId = guildId;
        this.actorId = actorId;
        this.amount = amount;
        this.balanceAfter = balanceAfter;
        this.reason = reason;
        this.createdAt = createdAt;
    }
    public long getEntryId() { return entryId; }
    public GuildId getGuildId() { return guildId; }
    public UUID getActorId() { return actorId; }
    public long getAmount() { return amount; }
    public long getBalanceAfter() { return balanceAfter; }
    public String getReason() { return reason; }
    public Instant getCreatedAt() { return createdAt; }
}

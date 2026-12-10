package com.guild.persistence;

import java.util.UUID;

/**
 * Immutable copy of what an administrator removed, kept after the guild row is gone.
 *
 * <p>This row intentionally has no foreign key to {@code guilds}: it must outlive the delete.
 * The payload is a bounded, deterministic line format so the SHA-256 can be recomputed and
 * compared later without any parser in the write path.</p>
 */
public final class GuildDeletionSnapshot {
    private final String snapshotKey;
    private final long deletedAt;
    private final long guildId;
    private final String guildName;
    private final UUID actorId;
    private final String actorName;
    private final String reason;
    private final int memberCount;
    private final long bankBalance;
    private final int pendingRewards;
    private final String auditKey;
    private final String payload;
    private final String payloadSha256;

    GuildDeletionSnapshot(String snapshotKey, long deletedAt, long guildId, String guildName, UUID actorId,
                          String actorName, String reason, int memberCount, long bankBalance, int pendingRewards,
                          String auditKey, String payload, String payloadSha256) {
        this.snapshotKey = snapshotKey;
        this.deletedAt = deletedAt;
        this.guildId = guildId;
        this.guildName = guildName;
        this.actorId = actorId;
        this.actorName = actorName;
        this.reason = reason;
        this.memberCount = memberCount;
        this.bankBalance = bankBalance;
        this.pendingRewards = pendingRewards;
        this.auditKey = auditKey;
        this.payload = payload;
        this.payloadSha256 = payloadSha256;
    }

    public String getSnapshotKey() { return snapshotKey; }
    public long getDeletedAt() { return deletedAt; }
    public long getGuildId() { return guildId; }
    public String getGuildName() { return guildName; }
    public UUID getActorId() { return actorId; }
    public String getActorName() { return actorName; }
    public String getReason() { return reason; }
    public int getMemberCount() { return memberCount; }
    public long getBankBalance() { return bankBalance; }
    public int getPendingRewards() { return pendingRewards; }
    public String getAuditKey() { return auditKey; }
    public String getPayload() { return payload; }
    public String getPayloadSha256() { return payloadSha256; }
}

package com.guild.persistence;

import com.guild.core.Guild;
import com.guild.core.GuildName;
import com.guild.core.GuildRole;
import com.guild.core.MemberTitle;

import java.util.List;
import java.util.UUID;

/**
 * Transactional administrative write surface.
 *
 * <p>Every mutating method takes the {@code updated_at} value the administrator was shown.
 * A mismatch aborts the transaction, so a confirmation page that went stale can never
 * overwrite a newer committed change or be replayed twice. Each mutation writes its audit
 * row inside the same transaction as the data change, so an audit row can never describe a
 * change that did not commit, and a committed change is never left unaudited.</p>
 *
 * <p>Every mutation returns the freshly reloaded aggregate so the caller can publish it to the
 * cache instead of mutating a snapshot it read earlier.</p>
 */
public interface AdminStore {
    /** Creates the audit and deletion-snapshot tables when absent. Idempotent. */
    void ensureSchema();

    /**
     * Whether this store can serve reads and writes right now.
     *
     * <p>A store whose tables are missing and whose configuration forbids creating them reports
     * {@code false} here instead of creating them behind the administrator's back, so the panel can
     * degrade to read-only pages with an explicit diagnostic.</p>
     */
    default boolean isAvailable() {
        return true;
    }

    /** Writes a standalone audit row (used for refused or failed attempts). */
    void recordAudit(AdminAuditEntry entry);

    /** Sets the level only; experience and bank balance are retained. */
    Guild setLevel(long guildId, int level, long expectedUpdatedAt, AdminAuditEntry audit);

    Guild setExperience(long guildId, long experience, long expectedUpdatedAt, AdminAuditEntry audit);

    /** Adds or subtracts experience. A result below zero is refused and nothing is committed. */
    Guild adjustExperience(long guildId, long delta, long expectedUpdatedAt, AdminAuditEntry audit);

    /**
     * Sets level and experience together. The caller has already validated the configured
     * level ceiling and the non-negative experience floor.
     */
    Guild setLevelAndExperience(long guildId, int level, long experience, long expectedUpdatedAt, AdminAuditEntry audit);

    Guild setName(long guildId, GuildName name, long expectedUpdatedAt, AdminAuditEntry audit);

    /**
     * Updates the profile columns. A {@code null} argument leaves that column unchanged; a
     * {@code null} {@code publicGuild} leaves the visibility flag unchanged.
     */
    Guild setProfile(long guildId, String tag, String tagColor, String motd, Boolean publicGuild,
                     long expectedUpdatedAt, AdminAuditEntry audit);

    /** Changes a member's role. Passing {@code OWNER} performs an explicit ownership transfer. */
    Guild setMemberRole(long guildId, UUID playerId, GuildRole role, long expectedUpdatedAt, AdminAuditEntry audit);

    /** Removes a member. The owner must be transferred first. */
    Guild removeMember(long guildId, UUID playerId, long expectedUpdatedAt, AdminAuditEntry audit);

    Guild transferOwnership(long guildId, UUID newOwnerId, long expectedUpdatedAt, AdminAuditEntry audit);

    Guild setMemberTitle(long guildId, UUID playerId, MemberTitle title, long expectedUpdatedAt, AdminAuditEntry audit);

    Guild setMemberNickname(long guildId, UUID playerId, String nickname, long expectedUpdatedAt, AdminAuditEntry audit);

    /** Sets the mute deadline in epoch milliseconds; {@code 0} clears the mute. */
    Guild setMemberMutedUntil(long guildId, UUID playerId, long mutedUntilEpochMillis, long expectedUpdatedAt,
                              AdminAuditEntry audit);

    /**
     * Audits, snapshots and deletes a guild in one transaction. Returns the stored snapshot so
     * the caller can report its key and checksum. The bank balance is archived, never paid out.
     */
    GuildDeletionSnapshot deleteGuild(long guildId, long expectedUpdatedAt, AdminAuditEntry audit,
                                      UUID actorId, String actorName, String reason,
                                      AdminGuildDeleteContributor contributor);

    List<AdminAuditEntry> recentAudit(int limit);

    List<GuildDeletionSnapshot> recentDeletions(int limit);
}

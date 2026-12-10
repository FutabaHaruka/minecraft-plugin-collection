package com.guild.bukkit.gui.admin;

import com.guild.bukkit.service.GuildView;
import com.guild.core.GuildRole;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Audited administrative read/write surface consumed by the server admin panel.
 *
 * <p>The panel never builds a command string and never grants a privilege: every
 * button resolves to one typed call here. Implementations run the change on the single
 * storage writer with an {@code updated_at} precondition and complete the returned
 * future only after the committed cache has been published, so a re-render reads the
 * new values and observers such as the buff service have already been notified.</p>
 *
 * <p>{@link #timestamps(long)} supplies the optimistic-lock version the confirmation
 * page shows. {@code GuildView} deliberately does not expose {@code updated_at}; a
 * confirmation page that went stale must be rejected rather than silently overwrite a
 * newer committed change.</p>
 *
 * <p>The granular profile and member methods mirror {@code GuildAdminOperations} one to
 * one, so the backend implements this port without an adapter and without duplicating
 * authorization. Storage and reconciliation stay optional: their defaults fail with a
 * clear message, so the panel explains the missing backend instead of throwing.</p>
 *
 * <p>A null implementation is legal: the panel then renders read-only pages and
 * explains on each write button that the audited backend is not wired.</p>
 */
public interface GuildAdminGateway {
    /** Persisted timestamps of one guild, or {@code null} when it no longer exists. */
    Timestamps timestamps(long guildId);

    /** Sets level and experience together through the audited store. */
    CompletableFuture<Mutation> setLevelAndExperience(Patch patch);

    /** Deletes a guild, storing the deletion snapshot inside the same transaction. */
    CompletableFuture<Mutation> deleteGuild(Patch patch);

    // ---------------------------------------------------------------- profile

    CompletableFuture<GuildView> rename(long guildId, String name, long expectedUpdatedAt, UUID actorId,
                                        String actorName, String reason);

    CompletableFuture<GuildView> setTag(long guildId, String tag, long expectedUpdatedAt, UUID actorId,
                                        String actorName, String reason);

    /** Sets the standalone tag color; an empty value clears it. */
    CompletableFuture<GuildView> setTagColor(long guildId, String color, long expectedUpdatedAt, UUID actorId,
                                             String actorName, String reason);

    CompletableFuture<GuildView> setMotd(long guildId, String motd, long expectedUpdatedAt, UUID actorId,
                                         String actorName, String reason);

    CompletableFuture<GuildView> setPublic(long guildId, boolean value, long expectedUpdatedAt, UUID actorId,
                                           String actorName, String reason);

    // ----------------------------------------------------------------- members

    CompletableFuture<GuildView> setMemberRole(long guildId, UUID playerId, String playerName, GuildRole role,
                                              long expectedUpdatedAt, UUID actorId, String actorName, String reason);

    CompletableFuture<GuildView> kickMember(long guildId, UUID playerId, String playerName,
                                            long expectedUpdatedAt, UUID actorId, String actorName, String reason);

    CompletableFuture<GuildView> transferOwnership(long guildId, UUID playerId, String playerName,
                                                   long expectedUpdatedAt, UUID actorId, String actorName,
                                                   String reason);

    /** Sets the mute deadline; {@code 0} clears it, a future instant mutes until then. */
    CompletableFuture<GuildView> setMemberMuted(long guildId, UUID playerId, String playerName,
                                                long mutedUntilEpochMillis, long expectedUpdatedAt, UUID actorId,
                                                String actorName, String reason);

    // ---------------------------------------------------------------- optional

    /** Read-only storage description; optional surface. */
    default CompletableFuture<StorageSummary> storageStatus() {
        return GuildAdminGateway.<StorageSummary>unavailable("存储状态后端未接入");
    }

    /** Read-only reward reconciliation page; optional surface. */
    default CompletableFuture<ReconciliationPage> reconciliation(int page, int pageSize) {
        return GuildAdminGateway.<ReconciliationPage>unavailable("活动对账后端未接入");
    }

    /** Shared failure for an optional surface that is not wired yet. */
    static <T> CompletableFuture<T> unavailable(String reason) {
        CompletableFuture<T> failed = new CompletableFuture<T>();
        failed.completeExceptionally(new IllegalStateException(reason));
        return failed;
    }

    /** Persisted creation/update instants of one guild. */
    final class Timestamps {
        private final long createdAt;
        private final long updatedAt;

        public Timestamps(long createdAt, long updatedAt) {
            this.createdAt = createdAt < 0L ? 0L : createdAt;
            this.updatedAt = updatedAt < 0L ? this.createdAt : updatedAt;
        }

        public long getCreatedAt() { return createdAt; }

        /** The {@code updated_at} value the administrator was shown. */
        public long getUpdatedAt() { return updatedAt; }
    }

    /** One audited level/experience or delete request. */
    final class Patch {
        private final long guildId;
        private final int level;
        private final long experience;
        private final long expectedUpdatedAt;
        private final UUID actorId;
        private final String actorName;
        private final String reason;

        private Patch(long guildId, int level, long experience, long expectedUpdatedAt, UUID actorId,
                      String actorName, String reason) {
            this.guildId = guildId;
            this.level = level;
            this.experience = experience;
            this.expectedUpdatedAt = expectedUpdatedAt;
            this.actorId = actorId;
            this.actorName = actorName;
            this.reason = reason;
        }

        public static Patch level(long guildId, int level, long experience, long expectedUpdatedAt, UUID actorId,
                                  String actorName, String reason) {
            return new Patch(guildId, level, experience, expectedUpdatedAt, actorId, actorName, reason);
        }

        public static Patch delete(long guildId, long expectedUpdatedAt, UUID actorId, String actorName,
                                   String reason) {
            return new Patch(guildId, 0, 0L, expectedUpdatedAt, actorId, actorName, reason);
        }

        public long getGuildId() { return guildId; }
        public int getLevel() { return level; }
        public long getExperience() { return experience; }
        public long getExpectedUpdatedAt() { return expectedUpdatedAt; }
        public UUID getActorId() { return actorId; }
        public String getActorName() { return actorName; }
        public String getReason() { return reason; }
    }

    /** Committed outcome of one audited write. */
    final class Mutation {
        private final long guildId;
        private final int level;
        private final long experience;
        private final String snapshotKey;
        private final String snapshotSha256;
        private final int cancelledRewards;

        public Mutation(long guildId, int level, long experience, String snapshotKey, String snapshotSha256,
                        int cancelledRewards) {
            this.guildId = guildId;
            this.level = level;
            this.experience = experience;
            this.snapshotKey = snapshotKey;
            this.snapshotSha256 = snapshotSha256;
            this.cancelledRewards = cancelledRewards < 0 ? 0 : cancelledRewards;
        }

        public long getGuildId() { return guildId; }
        public int getLevel() { return level; }
        public long getExperience() { return experience; }
        /** Key of the stored deletion snapshot, or {@code null} for a non-delete mutation. */
        public String getSnapshotKey() { return snapshotKey; }
        /** SHA-256 of the stored deletion snapshot, or {@code null} for a non-delete mutation. */
        public String getSnapshotSha256() { return snapshotSha256; }
        /** Pending rewards cancelled with the deleted guild. */
        public int getCancelledRewards() { return cancelledRewards; }
    }

    /** Read-only storage description; credentials and file paths are never part of it. */
    final class StorageSummary {
        private final String product;
        private final String dialect;
        private final boolean schemaPresent;
        private final boolean empty;
        private final String schemaVersion;
        private final List<String> tableCounts;
        private final List<String> missingTables;

        public StorageSummary(String product, String dialect, boolean schemaPresent, boolean empty,
                              String schemaVersion, List<String> tableCounts, List<String> missingTables) {
            this.product = product == null ? "未知" : product;
            this.dialect = dialect == null ? "未知" : dialect;
            this.schemaPresent = schemaPresent;
            this.empty = empty;
            this.schemaVersion = schemaVersion == null ? "-" : schemaVersion;
            this.tableCounts = Collections.unmodifiableList(new ArrayList<String>(
                    tableCounts == null ? Collections.<String>emptyList() : tableCounts));
            this.missingTables = Collections.unmodifiableList(new ArrayList<String>(
                    missingTables == null ? Collections.<String>emptyList() : missingTables));
        }

        public String getProduct() { return product; }
        public String getDialect() { return dialect; }
        public boolean isSchemaPresent() { return schemaPresent; }
        public boolean isEmpty() { return empty; }
        public String getSchemaVersion() { return schemaVersion; }
        public List<String> getTableCounts() { return tableCounts; }
        public List<String> getMissingTables() { return missingTables; }
    }

    /** One reward item awaiting, failing or needing reconciliation. */
    final class ReconciliationEntry {
        private final String playerId;
        private final long guildId;
        private final String date;
        private final int tier;
        private final String type;
        private final long amount;
        private final String state;
        private final int attempts;
        private final String detail;

        public ReconciliationEntry(String playerId, long guildId, String date, int tier, String type, long amount,
                                   String state, int attempts, String detail) {
            this.playerId = playerId == null ? "" : playerId;
            this.guildId = guildId;
            this.date = date == null ? "-" : date;
            this.tier = tier;
            this.type = type == null ? "-" : type;
            this.amount = amount;
            this.state = state == null ? "-" : state;
            this.attempts = attempts;
            this.detail = detail == null ? "" : detail;
        }

        public String getPlayerId() { return playerId; }
        public long getGuildId() { return guildId; }
        public String getDate() { return date; }
        public int getTier() { return tier; }
        public String getType() { return type; }
        public long getAmount() { return amount; }
        public String getState() { return state; }
        public int getAttempts() { return attempts; }
        public String getDetail() { return detail; }

        /** Items in these states must never be replayed automatically. */
        public boolean needsReconciliation() {
            return "IN_PROGRESS".equals(state) || "UNCERTAIN".equals(state);
        }
    }

    /** One page of reconciliation entries. */
    final class ReconciliationPage {
        private final List<ReconciliationEntry> entries;
        private final int total;
        private final int page;
        private final int pageSize;

        public ReconciliationPage(List<ReconciliationEntry> entries, int total, int page, int pageSize) {
            this.entries = Collections.unmodifiableList(new ArrayList<ReconciliationEntry>(
                    entries == null ? Collections.<ReconciliationEntry>emptyList() : entries));
            this.total = total < 0 ? 0 : total;
            this.page = page < 0 ? 0 : page;
            this.pageSize = pageSize <= 0 ? 45 : pageSize;
        }

        public List<ReconciliationEntry> getEntries() { return entries; }
        public int getTotal() { return total; }
        public int getPage() { return page; }
        public int getPageSize() { return pageSize; }
    }
}

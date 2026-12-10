package com.guild.bukkit.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Primary-thread registry for transient guild invitations and join requests.
 *
 * <p>Entries deliberately retain only immutable guild IDs, player UUIDs and expiry
 * timestamps. They are not persisted, so a plugin/server restart discards them.</p>
 */
public final class RequestRegistry {
    public static final long DEFAULT_TIMEOUT_MILLIS = 10L * 60L * 1000L;

    private final long timeoutMillis;
    private final Map<UUID, PendingEntry> invitations = new HashMap<UUID, PendingEntry>();
    private final Map<UUID, PendingEntry> requestsByPlayer = new HashMap<UUID, PendingEntry>();

    public RequestRegistry() {
        this(DEFAULT_TIMEOUT_MILLIS);
    }

    public RequestRegistry(long timeoutMillis) {
        if (timeoutMillis <= 0L) {
            throw new IllegalArgumentException("timeoutMillis must be positive");
        }
        this.timeoutMillis = timeoutMillis;
    }

    public void invite(UUID playerId, long guildId, long now) {
        invitations.put(requirePlayer(playerId), entry(playerId, guildId, now));
    }

    public void requestJoin(UUID playerId, long guildId, long now) {
        requestsByPlayer.put(requirePlayer(playerId), entry(playerId, guildId, now));
    }

    public PendingEntry invitation(UUID playerId, long now) {
        return liveEntry(invitations, requirePlayer(playerId), now);
    }

    public PendingEntry request(UUID playerId, long now) {
        return liveEntry(requestsByPlayer, requirePlayer(playerId), now);
    }

    public List<PendingEntry> requestsForGuild(long guildId, long now) {
        expire(now);
        List<PendingEntry> result = new ArrayList<PendingEntry>();
        for (PendingEntry request : requestsByPlayer.values()) {
            if (request.getGuildId() == guildId) {
                result.add(request);
            }
        }
        Collections.sort(result, new java.util.Comparator<PendingEntry>() {
            @Override public int compare(PendingEntry first, PendingEntry second) {
                return Long.compare(first.getCreatedAt(), second.getCreatedAt());
            }
        });
        return Collections.unmodifiableList(result);
    }

    public boolean declineInvitation(UUID playerId, long now) {
        return removeLive(invitations, requirePlayer(playerId), now);
    }

    public boolean cancelRequest(UUID playerId, long now) {
        return removeLive(requestsByPlayer, requirePlayer(playerId), now);
    }

    public void clearInvitation(UUID playerId) {
        invitations.remove(requirePlayer(playerId));
    }

    public void clearRequestsForPlayer(UUID playerId) {
        requestsByPlayer.remove(requirePlayer(playerId));
    }

    public void clearGuild(long guildId) {
        removeGuild(invitations, guildId);
        removeGuild(requestsByPlayer, guildId);
    }

    void clear() {
        invitations.clear();
        requestsByPlayer.clear();
    }

    /** Removes expired in-memory entries and returns how many were removed. */
    public int expire(long now) {
        return expire(invitations, now) + expire(requestsByPlayer, now);
    }

    private PendingEntry entry(UUID playerId, long guildId, long now) {
        if (guildId <= 0L) {
            throw new IllegalArgumentException("guildId must be positive");
        }
        return new PendingEntry(playerId, guildId, now, now + timeoutMillis);
    }

    private PendingEntry liveEntry(Map<UUID, PendingEntry> entries, UUID playerId, long now) {
        PendingEntry entry = entries.get(playerId);
        if (entry != null && entry.isExpiredAt(now)) {
            entries.remove(playerId);
            return null;
        }
        return entry;
    }

    private boolean removeLive(Map<UUID, PendingEntry> entries, UUID playerId, long now) {
        return liveEntry(entries, playerId, now) != null && entries.remove(playerId) != null;
    }

    private static int expire(Map<UUID, PendingEntry> entries, long now) {
        int removed = 0;
        for (Iterator<Map.Entry<UUID, PendingEntry>> iterator = entries.entrySet().iterator(); iterator.hasNext();) {
            if (iterator.next().getValue().isExpiredAt(now)) {
                iterator.remove();
                removed++;
            }
        }
        return removed;
    }

    private static void removeGuild(Map<UUID, PendingEntry> entries, long guildId) {
        for (Iterator<Map.Entry<UUID, PendingEntry>> iterator = entries.entrySet().iterator(); iterator.hasNext();) {
            if (iterator.next().getValue().getGuildId() == guildId) {
                iterator.remove();
            }
        }
    }

    private static UUID requirePlayer(UUID playerId) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        return playerId;
    }

    /** Immutable, ID-only pending invitation or join request. */
    public static final class PendingEntry {
        private final UUID playerId;
        private final long guildId;
        private final long createdAt;
        private final long expiresAt;

        private PendingEntry(UUID playerId, long guildId, long createdAt, long expiresAt) {
            this.playerId = playerId;
            this.guildId = guildId;
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
        }

        public UUID getPlayerId() {
            return playerId;
        }

        public long getGuildId() {
            return guildId;
        }

        public long getCreatedAt() {
            return createdAt;
        }

        public long getExpiresAt() {
            return expiresAt;
        }

        public boolean isExpiredAt(long now) {
            return now >= expiresAt;
        }
    }
}

package com.guild.bukkit.service;

import com.guild.persistence.PlayerSettings;
import com.guild.persistence.PlayerSettingsRepository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Persistent player-settings cache. Methods ending in {@code OnDatabaseThread}
 * perform JDBC through the supplied repository and must only be called by the
 * serial AsyncGuildOperations writer.
 */
public final class PlayerSettingsService {
    public enum Preference { INVITES, JOIN_NOTIFICATIONS }

    private final PlayerSettingsRepository repository;
    private final ConcurrentMap<UUID, PlayerSettings> cached = new ConcurrentHashMap<UUID, PlayerSettings>();

    public PlayerSettingsService(PlayerSettingsRepository repository) {
        if (repository == null) {
            throw new NullPointerException("repository");
        }
        this.repository = repository;
    }

    /** Returns the last persisted value loaded into memory, or the safe enabled default without JDBC. */
    public PlayerSettings getCachedOrDefault(UUID playerId) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        PlayerSettings settings = cached.get(playerId);
        return settings == null ? new PlayerSettings(playerId, true, true) : settings;
    }

    public PlayerSettings loadOnDatabaseThread(UUID playerId) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        PlayerSettings loaded = repository.getOrDefault(playerId);
        cached.put(playerId, loaded);
        return loaded;
    }

    /** Obtains an authoritative preference once and then serves later reads from memory. */
    public PlayerSettings getOrLoadOnDatabaseThread(UUID playerId) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        PlayerSettings cachedValue = cached.get(playerId);
        return cachedValue == null ? loadOnDatabaseThread(playerId) : cachedValue;
    }

    public PlayerSettings toggleOnDatabaseThread(UUID playerId, Preference preference) {
        if (playerId == null || preference == null) {
            throw new NullPointerException("playerId and preference are required");
        }
        PlayerSettings current = getOrLoadOnDatabaseThread(playerId);
        PlayerSettings changed;
        if (preference == Preference.INVITES) {
            changed = new PlayerSettings(playerId, !current.isGuildInvites(), current.isJoinNotifications());
        } else {
            changed = new PlayerSettings(playerId, current.isGuildInvites(), !current.isJoinNotifications());
        }
        repository.save(changed);
        cached.put(playerId, changed);
        return changed;
    }

    /** Filters recipients with an authoritative cached-or-JDBC preference lookup. */
    public List<UUID> notificationRecipientsOnDatabaseThread(List<UUID> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return Collections.emptyList();
        }
        List<UUID> allowed = new ArrayList<UUID>(candidates.size());
        for (UUID playerId : candidates) {
            if (playerId != null && getOrLoadOnDatabaseThread(playerId).isJoinNotifications()) {
                allowed.add(playerId);
            }
        }
        return Collections.unmodifiableList(allowed);
    }
}

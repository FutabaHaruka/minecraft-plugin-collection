package com.guild.core;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Mutable permission configuration owned by a Guild aggregate. */
public final class GuildPermissionSet {
    private final EnumMap<GuildPermissionKey, GuildRole> minimumRoles;

    public GuildPermissionSet() {
        this(null);
    }

    public GuildPermissionSet(Map<GuildPermissionKey, GuildRole> configuredRoles) {
        this.minimumRoles = new EnumMap<GuildPermissionKey, GuildRole>(GuildPermissionKey.class);
        for (GuildPermissionKey key : GuildPermissionKey.values()) {
            GuildRole role = configuredRoles == null ? null : configuredRoles.get(key);
            if (role != null) {
                minimumRoles.put(key, role);
            } else if (key != GuildPermissionKey.INVITE && key != GuildPermissionKey.KICK) {
                minimumRoles.put(key, key.getDefaultMinimumRole());
            }
        }
    }

    public static GuildPermissionSet defaults() {
        return new GuildPermissionSet();
    }

    public GuildRole getMinimumRole(GuildPermissionKey key) {
        requireKey(key);
        GuildRole role = minimumRoles.get(key);
        // Existing v4 guilds and new guilds inherit member management unless explicitly configured.
        return role == null ? minimumRoles.get(GuildPermissionKey.MEMBER_MANAGE) : role;
    }

    public void setMinimumRole(GuildPermissionKey key, GuildRole role) {
        requireKey(key);
        if (role == null) {
            throw new NullPointerException("role");
        }
        minimumRoles.put(key, role);
    }

    public boolean isAllowed(GuildRole role, GuildPermissionKey key) {
        return role != null && role.isAtLeast(getMinimumRole(key));
    }

    public Map<GuildPermissionKey, GuildRole> asMap() {
        return Collections.unmodifiableMap(new EnumMap<GuildPermissionKey, GuildRole>(minimumRoles));
    }

    public GuildPermissionSet copy() {
        return new GuildPermissionSet(minimumRoles);
    }

    private static void requireKey(GuildPermissionKey key) {
        if (key == null) {
            throw new NullPointerException("key");
        }
    }
}

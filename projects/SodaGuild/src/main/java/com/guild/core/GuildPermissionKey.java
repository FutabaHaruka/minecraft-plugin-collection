package com.guild.core;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Permission settings that may be delegated to a minimum guild role. */
public enum GuildPermissionKey {
    RENAME(GuildRole.OWNER),
    TITLE_EDIT(GuildRole.ADMIN),
    TITLE_COLOR(GuildRole.ADMIN),
    MEMBER_MANAGE(GuildRole.DEPUTY),
    ADMIN(GuildRole.OWNER),
    INVITE(GuildRole.DEPUTY),
    KICK(GuildRole.DEPUTY),
    TAG_EDIT(GuildRole.OWNER);

    private final GuildRole defaultMinimumRole;

    GuildPermissionKey(GuildRole defaultMinimumRole) {
        this.defaultMinimumRole = defaultMinimumRole;
    }

    public GuildRole getDefaultMinimumRole() {
        return defaultMinimumRole;
    }

    public GuildRole defaultMinimumRole() {
        return defaultMinimumRole;
    }

    public boolean isGrantedTo(GuildRole role) {
        return role != null && role.isAtLeast(defaultMinimumRole);
    }

    public static Map<GuildPermissionKey, GuildRole> defaultMinimumRoles() {
        EnumMap<GuildPermissionKey, GuildRole> defaults = new EnumMap<GuildPermissionKey, GuildRole>(GuildPermissionKey.class);
        for (GuildPermissionKey key : values()) {
            defaults.put(key, key.defaultMinimumRole);
        }
        return Collections.unmodifiableMap(defaults);
    }
}

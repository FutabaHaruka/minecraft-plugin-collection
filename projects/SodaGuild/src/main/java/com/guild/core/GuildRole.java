package com.guild.core;

/** Roles are ordered from the most to the least privileged. */
public enum GuildRole {
    OWNER(3, 3, "Owner"),
    DEPUTY(2, 2, "Deputy"),
    ADMIN(1, 1, "Admin"),
    MEMBER(0, 0, "Member");

    private final int rank;
    private final int legacyRole;
    private final String defaultTitle;

    GuildRole(int rank, int legacyRole, String defaultTitle) {
        this.rank = rank;
        this.legacyRole = legacyRole;
        this.defaultTitle = defaultTitle;
    }

    public int getRank() {
        return rank;
    }

    public int rank() {
        return rank;
    }

    /** Numeric role value used by the legacy guild tables. */
    public int getLegacyRole() {
        return legacyRole;
    }

    public int legacyRole() {
        return legacyRole;
    }

    public String getDefaultTitle() {
        return defaultTitle;
    }

    public boolean isAtLeast(GuildRole requiredRole) {
        return requiredRole != null && rank >= requiredRole.rank;
    }

    public boolean isHigherThan(GuildRole other) {
        return other != null && rank > other.rank;
    }

    /** A role can manage only roles strictly below it. */
    public boolean canManage(GuildRole targetRole) {
        return isHigherThan(targetRole);
    }

    public static GuildRole fromLegacyRole(int legacyRole) {
        for (GuildRole role : values()) {
            if (role.legacyRole == legacyRole) {
                return role;
            }
        }
        throw new IllegalArgumentException("Unknown legacy guild role: " + legacyRole);
    }

    public static GuildRole fromLegacy(int legacyRole) {
        return fromLegacyRole(legacyRole);
    }
}

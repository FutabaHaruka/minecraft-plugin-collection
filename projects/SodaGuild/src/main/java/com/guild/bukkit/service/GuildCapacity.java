package com.guild.bukkit.service;

/** Immutable member-capacity rule loaded from the guild configuration. */
public final class GuildCapacity {
    private final int baseMembers;
    private final int membersPerLevel;

    public GuildCapacity(int baseMembers, int membersPerLevel) {
        if (baseMembers < 1) {
            throw new IllegalArgumentException("guild.base-members must be at least 1");
        }
        if (membersPerLevel < 0) {
            throw new IllegalArgumentException("guild.members-per-level must not be negative");
        }
        this.baseMembers = baseMembers;
        this.membersPerLevel = membersPerLevel;
    }

    public int getBaseMembers() { return baseMembers; }
    public int getMembersPerLevel() { return membersPerLevel; }

    public int memberLimit(int level) {
        if (level < 1) {
            throw new IllegalArgumentException("level must be at least 1");
        }
        long result = (long) baseMembers + (long) (level - 1) * (long) membersPerLevel;
        return result > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) result;
    }

    public boolean canAddMember(int level, int currentMembers) {
        if (currentMembers < 0) {
            throw new IllegalArgumentException("currentMembers must not be negative");
        }
        return currentMembers < memberLimit(level);
    }
}

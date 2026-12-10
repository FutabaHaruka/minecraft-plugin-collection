package com.guild.persistence;

/**
 * Kind of one configured guild-online reward item.
 *
 * <p>Only {@link #GUILD_EXPERIENCE} is applied inside the settlement transaction. Every other type is an
 * external action and is therefore persisted as its own pending item with an explicit state.</p>
 */
public enum ActivityRewardType {
    GUILD_EXPERIENCE,
    MONEY,
    PLAYER_EXPERIENCE,
    COMMAND;

    /** External types must never be applied inside a database transaction. */
    public boolean isExternal() {
        return this != GUILD_EXPERIENCE;
    }

    public static ActivityRewardType fromStored(String value) {
        if (value == null) { throw new IllegalArgumentException("reward type must not be null"); }
        return valueOf(value.trim());
    }
}

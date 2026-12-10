package com.guild.persistence;

/** Audited administrative operation kinds. Stored by name, so historic rows stay readable. */
public enum AdminAction {
    SET_LEVEL,
    SET_EXPERIENCE,
    ADJUST_EXPERIENCE,
    SET_NAME,
    SET_TAG,
    SET_TAG_COLOR,
    SET_MOTD,
    SET_PUBLIC,
    /** Several profile fields changed through one confirmation. */
    SET_PROFILE,
    SET_MEMBER_ROLE,
    REMOVE_MEMBER,
    TRANSFER_OWNERSHIP,
    SET_MEMBER_TITLE,
    SET_MEMBER_NICKNAME,
    SET_MEMBER_MUTE,
    DELETE_GUILD
}

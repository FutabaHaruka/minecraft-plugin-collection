package com.guild.core;

import java.text.Normalizer;
import java.time.Instant;
import java.util.UUID;

/** A member record. Mutating methods are package-private so Guild owns invariants. */
public final class GuildMember {
    public static final int MAX_NICKNAME_LENGTH = 32;
    /** Represents an indefinite mute when passed to mutedUntilEpochMillis. */
    public static final long INDEFINITE_MUTE = Long.MAX_VALUE;

    private final UUID playerId;
    private GuildRole role;
    private MemberTitle customTitle;
    private String nickname;
    private final Instant joinedAt;
    private long contribution;
    private long dailyContribution;
    private long mutedUntilEpochMillis;

    public GuildMember(UUID playerId, GuildRole role) {
        this(playerId, role, MemberTitle.defaultTitle(), null, Instant.now(), 0L, 0L, 0L);
    }

    /**
     * Compatibility constructor. A true mute has no scheduled expiry and is
     * represented internally by {@link #INDEFINITE_MUTE}.
     */
    public GuildMember(UUID playerId, GuildRole role, MemberTitle customTitle, String nickname,
                       Instant joinedAt, long contribution, boolean muted) {
        this(playerId, role, customTitle, nickname, joinedAt, contribution, 0L,
                muted ? INDEFINITE_MUTE : 0L);
    }

    /** Constructor for persistence adapters. */
    public GuildMember(UUID playerId, GuildRole role, MemberTitle customTitle, String nickname,
                       Instant joinedAt, long contribution, long dailyContribution,
                       long mutedUntilEpochMillis) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        if (role == null) {
            throw new NullPointerException("role");
        }
        if (joinedAt == null) {
            throw new NullPointerException("joinedAt");
        }
        if (contribution < 0L || dailyContribution < 0L) {
            throw new IllegalArgumentException("contribution values must not be negative");
        }
        if (mutedUntilEpochMillis < 0L) {
            throw new IllegalArgumentException("mutedUntilEpochMillis must not be negative");
        }
        this.playerId = playerId;
        this.role = role;
        this.customTitle = customTitle == null ? MemberTitle.defaultTitle() : customTitle;
        this.nickname = normalizeNickname(nickname);
        this.joinedAt = joinedAt;
        this.contribution = contribution;
        this.dailyContribution = dailyContribution;
        this.mutedUntilEpochMillis = mutedUntilEpochMillis;
    }

    /** Epoch-millis recovery overload for persistence adapters. */
    public GuildMember(UUID playerId, GuildRole role, MemberTitle customTitle, String nickname,
                       long joinedAtEpochMillis, long contribution, long dailyContribution,
                       long mutedUntilEpochMillis) {
        this(playerId, role, customTitle, nickname, Instant.ofEpochMilli(joinedAtEpochMillis), contribution,
                dailyContribution, mutedUntilEpochMillis);
    }

    public UUID getPlayerId() {
        return playerId;
    }

    public UUID getUuid() {
        return playerId;
    }

    public UUID uuid() {
        return playerId;
    }

    public GuildRole getRole() {
        return role;
    }

    public MemberTitle getCustomTitle() {
        return customTitle;
    }

    public MemberTitle getTitle() {
        return customTitle;
    }

    public String getNickname() {
        return nickname;
    }

    public Instant getJoinedAt() {
        return joinedAt;
    }

    public long getJoinedAtEpochMillis() {
        return joinedAt.toEpochMilli();
    }

    public long getContribution() {
        return contribution;
    }

    public long getDailyContribution() {
        return dailyContribution;
    }

    public long getMutedUntilEpochMillis() {
        return mutedUntilEpochMillis;
    }

    /** Evaluates the persisted mute expiration against the system clock. */
    public boolean isMuted() {
        return isMutedAt(System.currentTimeMillis());
    }

    public boolean isMutedAt(long epochMillis) {
        return mutedUntilEpochMillis > epochMillis;
    }

    public GuildMember copy() {
        return new GuildMember(playerId, role, customTitle, nickname, joinedAt, contribution,
                dailyContribution, mutedUntilEpochMillis);
    }

    public GuildMember withRole(GuildRole newRole) {
        return new GuildMember(playerId, newRole, customTitle, nickname, joinedAt, contribution,
                dailyContribution, mutedUntilEpochMillis);
    }

    public GuildMember withCustomTitle(MemberTitle title) {
        return new GuildMember(playerId, role, title, nickname, joinedAt, contribution,
                dailyContribution, mutedUntilEpochMillis);
    }

    public GuildMember withNickname(String value) {
        return new GuildMember(playerId, role, customTitle, value, joinedAt, contribution,
                dailyContribution, mutedUntilEpochMillis);
    }

    public GuildMember withContribution(long value) {
        return new GuildMember(playerId, role, customTitle, nickname, joinedAt, value,
                dailyContribution, mutedUntilEpochMillis);
    }

    public GuildMember withDailyContribution(long value) {
        return new GuildMember(playerId, role, customTitle, nickname, joinedAt, contribution,
                value, mutedUntilEpochMillis);
    }

    public GuildMember withMuted(boolean value) {
        return withMutedUntilEpochMillis(value ? INDEFINITE_MUTE : 0L);
    }

    public GuildMember withMutedUntilEpochMillis(long value) {
        return new GuildMember(playerId, role, customTitle, nickname, joinedAt, contribution,
                dailyContribution, value);
    }

    void setRoleInternal(GuildRole newRole) {
        if (newRole == null) {
            throw new NullPointerException("newRole");
        }
        this.role = newRole;
    }

    void setCustomTitleInternal(MemberTitle title) {
        this.customTitle = title == null ? MemberTitle.defaultTitle() : title;
    }

    void setNicknameInternal(String value) {
        this.nickname = normalizeNickname(value);
    }

    void setContributionInternal(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("contribution must not be negative");
        }
        this.contribution = value;
    }

    void setDailyContributionInternal(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("daily contribution must not be negative");
        }
        this.dailyContribution = value;
    }

    void setMutedInternal(boolean value) {
        this.mutedUntilEpochMillis = value ? INDEFINITE_MUTE : 0L;
    }

    void setMutedUntilEpochMillisInternal(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("mutedUntilEpochMillis must not be negative");
        }
        this.mutedUntilEpochMillis = value;
    }

    private static String normalizeNickname(String value) {
        if (value == null) {
            return null;
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).trim();
        for (int index = 0; index < normalized.length();) {
            int codePoint = normalized.codePointAt(index);
            if (Character.isISOControl(codePoint)) {
                throw new IllegalArgumentException("Nickname may not contain control characters");
            }
            index += Character.charCount(codePoint);
        }
        if (normalized.length() == 0) {
            return null;
        }
        if (normalized.codePointCount(0, normalized.length()) > MAX_NICKNAME_LENGTH) {
            throw new IllegalArgumentException("Nickname must be at most " + MAX_NICKNAME_LENGTH + " characters");
        }
        return normalized;
    }
}

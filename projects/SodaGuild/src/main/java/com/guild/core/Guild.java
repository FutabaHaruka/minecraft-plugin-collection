package com.guild.core;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Guild aggregate root. All returned member and permission objects are copies,
 * so callers cannot bypass aggregate invariants.
 */
public final class Guild {
    public static final int MIN_LEVEL = 1;
    public static final int MAX_TAG_VISIBLE_LENGTH = 16;
    public static final int MAX_MOTD_VISIBLE_LENGTH = 256;

    private final GuildId guildId;
    private GuildName displayName;
    private UUID ownerId;
    private String tag;
    private String tagColor;
    private int level;
    private long experience;
    private long dailyExperience;
    private String motd;
    private boolean publicGuild;
    private long bankBalance;
    private final long createdAt;
    private long updatedAt;
    private final GuildPermissionSet permissions;
    private final LinkedHashMap<UUID, GuildMember> members;

    public Guild(GuildId guildId, GuildName displayName, UUID ownerId) {
        this(guildId, displayName, ownerId, System.currentTimeMillis());
    }

    private Guild(GuildId guildId, GuildName displayName, UUID ownerId, long initialTimestamp) {
        this(guildId, displayName, ownerId, "", "", MIN_LEVEL, 0L, 0L, "", false, 0L,
                initialTimestamp, initialTimestamp, GuildPermissionSet.defaults(), singletonOwner(ownerId));
    }

    public Guild(long guildId, String displayName, UUID ownerId) {
        this(new GuildId(guildId), new GuildName(displayName), ownerId);
    }

    /** Compatibility recovery constructor; new timestamp and daily fields default safely. */
    public Guild(GuildId guildId, GuildName displayName, UUID ownerId, String tag, int level,
                 long experience, String motd, boolean publicGuild, long bankBalance,
                 GuildPermissionSet permissions, Collection<GuildMember> members) {
        this(guildId, displayName, ownerId, tag, level, experience, motd, publicGuild, bankBalance,
                permissions, members, System.currentTimeMillis());
    }

    private Guild(GuildId guildId, GuildName displayName, UUID ownerId, String tag, int level,
                  long experience, String motd, boolean publicGuild, long bankBalance,
                  GuildPermissionSet permissions, Collection<GuildMember> members, long initialTimestamp) {
        this(guildId, displayName, ownerId, tag, "", level, experience, 0L, motd, publicGuild, bankBalance,
                initialTimestamp, initialTimestamp, permissions, members);
    }

    /**
     * Constructor for persistence adapters. The member collection must contain exactly one owner.
     * All timestamps are epoch milliseconds and are retained exactly by {@link #copy()}.
     */
    public Guild(GuildId guildId, GuildName displayName, UUID ownerId, String tag, int level,
                 long experience, long dailyExperience, String motd, boolean publicGuild, long bankBalance,
                 long createdAt, long updatedAt, GuildPermissionSet permissions,
                 Collection<GuildMember> members) {
        this(guildId, displayName, ownerId, tag, "", level, experience, dailyExperience, motd, publicGuild,
                bankBalance, createdAt, updatedAt, permissions, members);
    }

    /** Persistence constructor that also restores the stored tag color. */
    public Guild(GuildId guildId, GuildName displayName, UUID ownerId, String tag, String tagColor, int level,
                 long experience, long dailyExperience, String motd, boolean publicGuild, long bankBalance,
                 long createdAt, long updatedAt, GuildPermissionSet permissions,
                 Collection<GuildMember> members) {
        if (guildId == null) {
            throw new NullPointerException("guildId");
        }
        if (displayName == null) {
            throw new NullPointerException("displayName");
        }
        if (ownerId == null) {
            throw new NullPointerException("ownerId");
        }
        if (members == null) {
            throw new NullPointerException("members");
        }
        if (level < MIN_LEVEL) {
            throw new IllegalArgumentException("level must be at least " + MIN_LEVEL);
        }
        if (experience < 0L || dailyExperience < 0L || bankBalance < 0L) {
            throw new IllegalArgumentException("experience values and bank balance must not be negative");
        }
        if (createdAt < 0L || updatedAt < createdAt) {
            throw new IllegalArgumentException("timestamps must be non-negative and updatedAt must not precede createdAt");
        }

        this.guildId = guildId;
        this.displayName = displayName;
        this.ownerId = ownerId;
        this.tag = normalizeLegacyText(tag, "tag", MAX_TAG_VISIBLE_LENGTH, true);
        this.tagColor = LegacyColorCodec.readStoredColor(tagColor);
        this.level = level;
        this.experience = experience;
        this.dailyExperience = dailyExperience;
        this.motd = normalizeLegacyText(motd, "motd", MAX_MOTD_VISIBLE_LENGTH, true);
        this.publicGuild = publicGuild;
        this.bankBalance = bankBalance;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.permissions = permissions == null ? GuildPermissionSet.defaults() : permissions.copy();
        this.members = new LinkedHashMap<UUID, GuildMember>();
        for (GuildMember member : members) {
            addRestoredMember(member);
        }
        assertInvariants();
    }

    /** Alternate persistence overload with timestamp fields adjacent to bank state. */
    public Guild(GuildId guildId, GuildName displayName, UUID ownerId, String tag, int level,
                 long experience, String motd, boolean publicGuild, long bankBalance,
                 long dailyExperience, long createdAt, long updatedAt, GuildPermissionSet permissions,
                 Collection<GuildMember> members) {
        this(guildId, displayName, ownerId, tag, level, experience, dailyExperience, motd, publicGuild,
                bankBalance, createdAt, updatedAt, permissions, members);
    }

    public Guild(GuildId guildId, GuildName displayName, UUID ownerId, String tag, int level,
                 long experience, String motd, boolean publicGuild, long bankBalance,
                 Map<GuildPermissionKey, GuildRole> permissions, Collection<GuildMember> members) {
        this(guildId, displayName, ownerId, tag, level, experience, motd, publicGuild, bankBalance,
                new GuildPermissionSet(permissions), members);
    }

    public Guild(GuildId guildId, GuildName displayName, UUID ownerId, String tag, int level,
                 long experience, long dailyExperience, String motd, boolean publicGuild, long bankBalance,
                 long createdAt, long updatedAt, Map<GuildPermissionKey, GuildRole> permissions,
                 Collection<GuildMember> members) {
        this(guildId, displayName, ownerId, tag, level, experience, dailyExperience, motd, publicGuild,
                bankBalance, createdAt, updatedAt, new GuildPermissionSet(permissions), members);
    }

    public GuildId getGuildId() {
        return guildId;
    }

    public GuildId getId() {
        return guildId;
    }

    public GuildName getDisplayName() {
        return displayName;
    }

    public GuildName getName() {
        return displayName;
    }

    public UUID getOwnerId() {
        return ownerId;
    }

    public String getTag() {
        return tag;
    }

    /** Independent tag color in ampersand form, or empty when the tag keeps its inline formatting. */
    public String getTagColor() {
        return tagColor;
    }

    /** Effective tag text for display; an explicit color overrides inline formatting. */
    public String getTagDisplay() {
        if (tagColor.isEmpty()) {
            return tag;
        }
        return tagColor + LegacyColorCodec.strip(tag);
    }

    public int getLevel() {
        return level;
    }

    public long getExperience() {
        return experience;
    }

    public long getDailyExperience() {
        return dailyExperience;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public String getMotd() {
        return motd;
    }

    public boolean isPublic() {
        return publicGuild;
    }

    public boolean isPublicGuild() {
        return publicGuild;
    }

    public long getBankBalance() {
        return bankBalance;
    }

    /** Returns a detached permission snapshot. */
    public GuildPermissionSet getPermissions() {
        return permissions.copy();
    }

    /** Returns a detached, unmodifiable member snapshot keyed by UUID. */
    public Map<UUID, GuildMember> getMembers() {
        LinkedHashMap<UUID, GuildMember> copy = new LinkedHashMap<UUID, GuildMember>();
        for (Map.Entry<UUID, GuildMember> entry : members.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().copy());
        }
        return Collections.unmodifiableMap(copy);
    }

    public List<GuildMember> getMemberList() {
        List<GuildMember> copy = new ArrayList<GuildMember>(members.size());
        for (GuildMember member : members.values()) {
            copy.add(member.copy());
        }
        return Collections.unmodifiableList(copy);
    }

    /** Returns a detached member, or null when the UUID is not in this guild. */
    public GuildMember getMember(UUID playerId) {
        GuildMember member = members.get(requirePlayerId(playerId));
        return member == null ? null : member.copy();
    }

    public boolean hasMember(UUID playerId) {
        return members.containsKey(requirePlayerId(playerId));
    }

    public void rename(String name) {
        rename(new GuildName(name));
    }

    public void rename(GuildName name) {
        if (name == null) {
            throw new NullPointerException("name");
        }
        this.displayName = name;
        touch();
    }

    public void setTag(String value) {
        this.tag = normalizeLegacyText(value, "tag", MAX_TAG_VISIBLE_LENGTH, true);
        touch();
    }

    /** Sets the independent tag color; null or empty clears it and restores inline tag formatting. */
    public void setTagColor(String value) {
        if (value == null || value.trim().isEmpty()) {
            this.tagColor = "";
        } else {
            String normalized = value.trim().toLowerCase(java.util.Locale.ROOT);
            if (!LegacyColorCodec.isSingleColor(normalized)) {
                throw new IllegalArgumentException("标签颜色必须是 &0 到 &f 之间的单个颜色代码");
            }
            this.tagColor = normalized;
        }
        touch();
    }

    public void setMotd(String value) {
        this.motd = normalizeLegacyText(value, "motd", MAX_MOTD_VISIBLE_LENGTH, true);
        touch();
    }

    public void setPublic(boolean value) {
        this.publicGuild = value;
        touch();
    }

    public void setPublicGuild(boolean value) {
        setPublic(value);
    }

    public void setLevel(int value) {
        if (value < MIN_LEVEL) {
            throw new IllegalArgumentException("level must be at least " + MIN_LEVEL);
        }
        this.level = value;
        touch();
    }

    public void setExperience(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("experience must not be negative");
        }
        this.experience = value;
        touch();
    }

    public void addExperience(long value) {
        if (value < 0L || value > Long.MAX_VALUE - experience) {
            throw new IllegalArgumentException("invalid experience increment");
        }
        this.experience += value;
        touch();
    }

    public void setDailyExperience(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("daily experience must not be negative");
        }
        this.dailyExperience = value;
        touch();
    }

    public void addDailyExperience(long value) {
        if (value < 0L || value > Long.MAX_VALUE - dailyExperience) {
            throw new IllegalArgumentException("invalid daily experience increment");
        }
        this.dailyExperience += value;
        touch();
    }

    public void resetDailyExperience() {
        this.dailyExperience = 0L;
        touch();
    }

    public void setBankBalance(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("bank balance must not be negative");
        }
        this.bankBalance = value;
        touch();
    }

    public void deposit(long amount) {
        if (amount < 0L || amount > Long.MAX_VALUE - bankBalance) {
            throw new IllegalArgumentException("invalid deposit amount");
        }
        bankBalance += amount;
        touch();
    }

    /** Attempts a withdrawal without ever producing a negative balance. */
    public boolean withdraw(long amount) {
        if (amount < 0L) {
            throw new IllegalArgumentException("withdrawal amount must not be negative");
        }
        if (amount > bankBalance) {
            return false;
        }
        bankBalance -= amount;
        touch();
        return true;
    }

    public void setPermissionMinimumRole(GuildPermissionKey key, GuildRole role) {
        permissions.setMinimumRole(key, role);
        touch();
    }

    public GuildRole getPermissionMinimumRole(GuildPermissionKey key) {
        return permissions.getMinimumRole(key);
    }

    public boolean hasPermission(UUID playerId, GuildPermissionKey key) {
        GuildMember member = members.get(requirePlayerId(playerId));
        return member != null && permissions.isAllowed(member.getRole(), key);
    }

    public void addMember(UUID playerId) {
        addMember(new GuildMember(playerId, GuildRole.MEMBER));
    }

    public void addMember(GuildMember member) {
        if (member == null) {
            throw new NullPointerException("member");
        }
        if (member.getRole() == GuildRole.OWNER) {
            throw new IllegalArgumentException("Use transferOwnership to assign the owner role");
        }
        UUID playerId = member.getPlayerId();
        if (members.containsKey(playerId)) {
            throw new IllegalArgumentException("Player is already a guild member: " + playerId);
        }
        members.put(playerId, member.copy());
        assertInvariants();
        touch();
    }

    public void removeMember(UUID playerId) {
        playerId = requirePlayerId(playerId);
        if (ownerId.equals(playerId)) {
            throw new IllegalStateException("The guild owner cannot be removed; transfer ownership first");
        }
        if (members.remove(playerId) == null) {
            throw new IllegalArgumentException("Player is not a guild member: " + playerId);
        }
        assertInvariants();
        touch();
    }

    /** Promotes another member to owner and demotes the former owner to deputy. */
    public void transferOwnership(UUID newOwnerId) {
        newOwnerId = requirePlayerId(newOwnerId);
        if (ownerId.equals(newOwnerId)) {
            return;
        }
        GuildMember newOwner = requireMember(newOwnerId);
        GuildMember oldOwner = requireMember(ownerId);
        oldOwner.setRoleInternal(GuildRole.DEPUTY);
        newOwner.setRoleInternal(GuildRole.OWNER);
        ownerId = newOwnerId;
        assertInvariants();
        touch();
    }

    public void setOwner(UUID newOwnerId) {
        transferOwnership(newOwnerId);
    }

    /** Changes a non-owner's role. Passing OWNER performs an explicit ownership transfer. */
    public void changeMemberRole(UUID playerId, GuildRole newRole) {
        if (newRole == null) {
            throw new NullPointerException("newRole");
        }
        playerId = requirePlayerId(playerId);
        if (newRole == GuildRole.OWNER) {
            transferOwnership(playerId);
            return;
        }
        if (ownerId.equals(playerId)) {
            throw new IllegalStateException("The owner role can only change through transferOwnership");
        }
        requireMember(playerId).setRoleInternal(newRole);
        assertInvariants();
        touch();
    }

    public void setMemberTitle(UUID playerId, MemberTitle title) {
        requireMember(requirePlayerId(playerId)).setCustomTitleInternal(title);
        touch();
    }

    public void clearMemberTitle(UUID playerId) {
        setMemberTitle(playerId, MemberTitle.clear());
    }

    public void setMemberNickname(UUID playerId, String nickname) {
        requireMember(requirePlayerId(playerId)).setNicknameInternal(nickname);
        touch();
    }

    public void setMemberMuted(UUID playerId, boolean muted) {
        requireMember(requirePlayerId(playerId)).setMutedInternal(muted);
        touch();
    }

    public void setMemberMutedUntilEpochMillis(UUID playerId, long mutedUntilEpochMillis) {
        requireMember(requirePlayerId(playerId)).setMutedUntilEpochMillisInternal(mutedUntilEpochMillis);
        touch();
    }

    public void setMemberContribution(UUID playerId, long contribution) {
        requireMember(requirePlayerId(playerId)).setContributionInternal(contribution);
        touch();
    }

    public void addMemberContribution(UUID playerId, long amount) {
        GuildMember member = requireMember(requirePlayerId(playerId));
        if (amount < 0L || amount > Long.MAX_VALUE - member.getContribution()) {
            throw new IllegalArgumentException("invalid contribution increment");
        }
        member.setContributionInternal(member.getContribution() + amount);
        touch();
    }

    public void setMemberDailyContribution(UUID playerId, long contribution) {
        requireMember(requirePlayerId(playerId)).setDailyContributionInternal(contribution);
        touch();
    }

    public void addMemberDailyContribution(UUID playerId, long amount) {
        GuildMember member = requireMember(requirePlayerId(playerId));
        if (amount < 0L || amount > Long.MAX_VALUE - member.getDailyContribution()) {
            throw new IllegalArgumentException("invalid daily contribution increment");
        }
        member.setDailyContributionInternal(member.getDailyContribution() + amount);
        touch();
    }

    public void resetDailyContributions() {
        for (GuildMember member : members.values()) {
            member.setDailyContributionInternal(0L);
        }
        touch();
    }

    /** Deep copy suitable for persistence boundaries and safe read snapshots. */
    public Guild copy() {
        return new Guild(guildId, displayName, ownerId, tag, tagColor, level, experience, dailyExperience, motd,
                publicGuild, bankBalance, createdAt, updatedAt, permissions, memberCopies());
    }

    public Guild snapshot() {
        return copy();
    }

    private void addRestoredMember(GuildMember member) {
        if (member == null) {
            throw new NullPointerException("members contains null");
        }
        UUID playerId = member.getPlayerId();
        if (this.members.put(playerId, member.copy()) != null) {
            throw new IllegalArgumentException("Duplicate guild member: " + playerId);
        }
    }

    private Collection<GuildMember> memberCopies() {
        List<GuildMember> copy = new ArrayList<GuildMember>(members.size());
        for (GuildMember member : members.values()) {
            copy.add(member.copy());
        }
        return copy;
    }

    private GuildMember requireMember(UUID playerId) {
        GuildMember member = members.get(playerId);
        if (member == null) {
            throw new IllegalArgumentException("Player is not a guild member: " + playerId);
        }
        return member;
    }

    private static UUID requirePlayerId(UUID playerId) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        return playerId;
    }

    /** Advances the persistence revision timestamp even within one clock millisecond. */
    private void touch() {
        long now = System.currentTimeMillis();
        if (updatedAt == Long.MAX_VALUE) {
            return;
        }
        updatedAt = Math.max(now, updatedAt + 1L);
    }

    private void assertInvariants() {
        GuildMember owner = members.get(ownerId);
        if (owner == null || owner.getRole() != GuildRole.OWNER) {
            throw new IllegalStateException("Guild owner must be a member with the OWNER role");
        }
        int ownerCount = 0;
        for (Map.Entry<UUID, GuildMember> entry : members.entrySet()) {
            if (!entry.getKey().equals(entry.getValue().getPlayerId())) {
                throw new IllegalStateException("Member map key does not match member UUID");
            }
            if (entry.getValue().getRole() == GuildRole.OWNER) {
                ownerCount++;
            }
        }
        if (ownerCount != 1) {
            throw new IllegalStateException("A guild must have exactly one owner");
        }
    }

    private static Collection<GuildMember> singletonOwner(UUID ownerId) {
        if (ownerId == null) {
            throw new NullPointerException("ownerId");
        }
        return Collections.singletonList(new GuildMember(ownerId, GuildRole.OWNER));
    }

    private static String normalizeLegacyText(String value, String field, int maximumLength, boolean emptyAllowed) {
        if (value == null) {
            return emptyAllowed ? "" : failNull(field);
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
        try {
            normalized = LegacyColorCodec.normalize(normalized);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid " + field + ": " + exception.getMessage(), exception);
        }
        if (!emptyAllowed && LegacyColorCodec.visibleLength(normalized) == 0) {
            throw new IllegalArgumentException(field + " must contain visible text");
        }
        if (LegacyColorCodec.visibleLength(normalized) > maximumLength) {
            throw new IllegalArgumentException(field + " must be at most " + maximumLength + " visible characters");
        }
        return normalized;
    }

    private static String failNull(String field) {
        throw new NullPointerException(field);
    }
}

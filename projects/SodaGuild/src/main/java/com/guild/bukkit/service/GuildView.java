package com.guild.bukkit.service;

import com.guild.core.Guild;
import com.guild.core.GuildMember;
import com.guild.core.LegacyColorCodec;
import com.guild.core.MemberTitle;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Immutable adapter snapshot; it never exposes the mutable core aggregate. */
public final class GuildView {
    private final long id;
    private final String name;
    private final String namePlain;
    private final String normalizedName;
    private final String tag;
    private final String tagColor;
    private final String tagDisplay;
    private final UUID ownerId;
    private final int level;
    private final long experience;
    private final String motd;
    private final boolean publicGuild;
    private final long bankBalance;
    private final List<MemberView> members;

    private GuildView(long id, String name, String namePlain, String normalizedName, String tag, String tagColor,
                      String tagDisplay, UUID ownerId,
                      int level, long experience, String motd, boolean publicGuild, long bankBalance,
                      List<MemberView> members) {
        this.id = id;
        this.name = name;
        this.namePlain = namePlain;
        this.normalizedName = normalizedName;
        this.tag = tag;
        this.tagColor = tagColor;
        this.tagDisplay = tagDisplay;
        this.ownerId = ownerId;
        this.level = level;
        this.experience = experience;
        this.motd = motd;
        this.publicGuild = publicGuild;
        this.bankBalance = bankBalance;
        this.members = Collections.unmodifiableList(new ArrayList<MemberView>(members));
    }

    static GuildView from(Guild guild) {
        List<MemberView> members = new ArrayList<MemberView>();
        for (GuildMember member : guild.getMemberList()) {
            members.add(MemberView.from(member));
        }
        return new GuildView(guild.getId().value(), guild.getName().getDisplay(), guild.getName().getPlain(),
                guild.getName().getNormalized(), guild.getTag(), guild.getTagColor(), guild.getTagDisplay(),
                guild.getOwnerId(), guild.getLevel(),
                guild.getExperience(), guild.getMotd(), guild.isPublicGuild(), guild.getBankBalance(), members);
    }

    public long getId() { return id; }
    public String getName() { return name; }
    public String getNamePlain() { return namePlain; }
    public String getNormalizedName() { return normalizedName; }
    public String getTag() { return tag; }
    /** Independent color in ampersand form, or empty when the tag keeps its inline formatting. */
    public String getTagColor() { return tagColor; }
    /** Effective tag text in ampersand form, applying the explicit color when one is set. */
    public String getTagDisplay() { return tagDisplay; }
    public String getTagLegacy() { return LegacyColorCodec.translate(tagDisplay); }
    public UUID getOwnerId() { return ownerId; }
    public int getLevel() { return level; }
    public long getExperience() { return experience; }
    public String getMotd() { return motd; }
    public boolean isPublicGuild() { return publicGuild; }
    public long getBankBalance() { return bankBalance; }
    public List<MemberView> getMembers() { return members; }
    public int getMemberCount() { return members.size(); }

    public MemberView getMember(UUID playerId) {
        for (MemberView member : members) {
            if (member.getPlayerId().equals(playerId)) {
                return member;
            }
        }
        return null;
    }

    public static final class MemberView {
        private final UUID playerId;
        private final String role;
        private final int roleLevel;
        private final String title;
        private final String titlePlain;
        private final String nickname;
        private final Instant joinedAt;
        private final long contribution;
        private final long dailyContribution;
        private final boolean muted;

        private MemberView(UUID playerId, String role, int roleLevel, String title, String titlePlain, String nickname,
                           Instant joinedAt, long contribution, long dailyContribution, boolean muted) {
            this.playerId = playerId;
            this.role = role;
            this.roleLevel = roleLevel;
            this.title = title;
            this.titlePlain = titlePlain;
            this.nickname = nickname;
            this.joinedAt = joinedAt;
            this.contribution = contribution;
            this.dailyContribution = dailyContribution;
            this.muted = muted;
        }

        private static MemberView from(GuildMember member) {
            MemberTitle memberTitle = member.getCustomTitle();
            String title = memberTitle.renderLegacy(member.getRole());
            return new MemberView(member.getPlayerId(), member.getRole().name(), member.getRole().getRank(), title,
                    LegacyColorCodec.strip(memberTitle.getFormatting() +
                            (memberTitle.hasCustomText() ? memberTitle.getCustomText() : member.getRole().getDefaultTitle())),
                    member.getNickname(), member.getJoinedAt(), member.getContribution(), member.getDailyContribution(), member.isMuted());
        }

        public UUID getPlayerId() { return playerId; }
        public String getRole() { return role; }
        public int getRoleLevel() { return roleLevel; }
        public String getTitle() { return title; }
        public String getTitlePlain() { return titlePlain; }
        public String getNickname() { return nickname; }
        public String getDisplayName(String fallback) { return nickname == null ? fallback : nickname; }
        public Instant getJoinedAt() { return joinedAt; }
        public long getContribution() { return contribution; }
        public long getDailyContribution() { return dailyContribution; }
        public boolean isMuted() { return muted; }
    }
}

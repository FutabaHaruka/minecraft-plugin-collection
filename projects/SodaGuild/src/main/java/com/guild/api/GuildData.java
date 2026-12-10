package com.guild.api;

import com.guild.bukkit.service.GuildView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Deprecated-compatible immutable guild DTO; it deliberately does not expose core entities. */
public final class GuildData {
    private final long id;
    private final String name;
    private final String tag;
    private final UUID ownerId;
    private final int level;
    private final long experience;
    private final String motd;
    private final long bankBalance;
    private final List<UUID> members;

    private GuildData(long id, String name, String tag, UUID ownerId, int level, long experience, String motd,
                      long bankBalance, List<UUID> members) {
        this.id = id;
        this.name = name;
        this.tag = tag;
        this.ownerId = ownerId;
        this.level = level;
        this.experience = experience;
        this.motd = motd;
        this.bankBalance = bankBalance;
        this.members = Collections.unmodifiableList(new ArrayList<UUID>(members));
    }

    public static GuildData fromView(GuildView view) {
        List<UUID> members = new ArrayList<UUID>();
        for (GuildView.MemberView member : view.getMembers()) members.add(member.getPlayerId());
        return new GuildData(view.getId(), view.getName(), view.getTag(), view.getOwnerId(), view.getLevel(),
                view.getExperience(), view.getMotd(), view.getBankBalance(), members);
    }

    public long getId() { return id; }
    public String getName() { return name; }
    public String getTag() { return tag; }
    public UUID getOwnerId() { return ownerId; }
    public int getLevel() { return level; }
    public long getExperience() { return experience; }
    public String getMotd() { return motd; }
    public long getBankBalance() { return bankBalance; }
    public List<UUID> getMembers() { return members; }
    public int getMemberCount() { return members.size(); }
}

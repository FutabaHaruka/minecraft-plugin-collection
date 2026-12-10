package com.guild.bukkit.placeholder;

import com.guild.bukkit.service.GuildView;
import com.guild.core.Guild;
import com.guild.core.GuildMember;
import com.guild.core.LegacyColorCodec;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe chat display snapshot store.
 *
 * <p>One immutable {@link Display} instance is published per guild and shared by every member of that
 * guild, so a chat placeholder lookup is a single {@link ConcurrentMap#get} with no allocation, no
 * Bukkit call and no repository access. It is therefore safe for asynchronous chat renderers.</p>
 *
 * <p>Publishing stays local to the committed guild: the rendered display values are compared with the
 * last published record and reused when unchanged, and other guilds are never scanned. Experience and
 * bank balance are deliberately not part of a snapshot, so those commits change no chat value.
 * Mutating methods must be called from the Bukkit primary thread; reads are lock free.</p>
 */
public final class GuildDisplaySnapshots {
    public static final String DEFAULT_NAME_FORMAT = "&7[{name}&7] ";
    public static final String DEFAULT_TAG_FORMAT = "&7[{tag}&7] ";

    private final String namePrefix;
    private final String nameSuffix;
    private final String nameFormat;
    private final String tagFormat;
    private final boolean tagEnabled;
    private final ConcurrentMap<UUID, Display> byMember = new ConcurrentHashMap<UUID, Display>();
    private final ConcurrentMap<Long, Record> byGuild = new ConcurrentHashMap<Long, Record>();

    /**
     * @param namePrefix legacy text placed before the guild name, may be {@code null}
     * @param nameSuffix legacy text placed after the guild name, may be {@code null}
     * @param nameFormat legacy chat prefix template used when no tag block is shown, may be {@code null}
     * @param tagFormat  legacy chat prefix template used when a tag block is shown, may be {@code null}
     * @param tagEnabled whether tags are enabled; a disabled tag always falls back to the name template
     */
    public GuildDisplaySnapshots(String namePrefix, String nameSuffix, String nameFormat, String tagFormat,
                                 boolean tagEnabled) {
        this.namePrefix = GuildChatFormats.translate(namePrefix == null ? "" : namePrefix);
        this.nameSuffix = GuildChatFormats.translate(nameSuffix == null ? "" : nameSuffix);
        this.nameFormat = nameFormat == null ? "" : nameFormat;
        this.tagFormat = tagFormat == null ? "" : tagFormat;
        this.tagEnabled = tagEnabled;
    }

    /**
     * Publishes every member of the guild, pruning members that are no longer in it.
     *
     * <p>Call after load, create, rename, tag/tag-color change, level change and any commit that may have
     * changed membership. The cost is bounded by this one guild's member list: other guilds are never
     * scanned, and when the guild display values did not change the previously published immutable
     * {@link Display} instance is reused instead of being rendered again.</p>
     */
    public void publish(Guild guild) {
        if (guild == null) {
            return;
        }
        Long guildId = Long.valueOf(guild.getId().value());
        Display rendered = render(guild);
        Record previous = byGuild.get(guildId);
        Display display = previous != null && previous.key.equals(rendered.key()) ? previous.display : rendered;
        Set<UUID> published = new HashSet<UUID>();
        for (GuildMember member : guild.getMemberList()) {
            UUID playerId = member.getPlayerId();
            published.add(playerId);
            byMember.put(playerId, display);
        }
        if (previous != null) {
            for (UUID stale : previous.memberIds) {
                if (!published.contains(stale)) {
                    byMember.remove(stale);
                }
            }
        }
        byGuild.put(guildId, new Record(display.key(), display, published));
    }

    /** Publishes a single member; falls back to a full guild publish when the guild display changed. */
    public void publishMember(Guild guild, UUID playerId) {
        if (guild == null || playerId == null) {
            return;
        }
        Display rendered = render(guild);
        Record previous = byGuild.get(Long.valueOf(guild.getId().value()));
        if (previous == null || !previous.key.equals(rendered.key())) {
            publish(guild);
            return;
        }
        previous.memberIds.add(playerId);
        byMember.put(playerId, previous.display);
    }

    /** Drops one member; call after a member left, was kicked or was removed by an administrative action. */
    public void removeMember(Guild guild, UUID playerId) {
        if (playerId == null) {
            return;
        }
        byMember.remove(playerId);
        if (guild == null) {
            return;
        }
        Record previous = byGuild.get(Long.valueOf(guild.getId().value()));
        if (previous != null) {
            previous.memberIds.remove(playerId);
        }
    }

    /** Drops every member of the guild; call before or after a disband so no stale entry survives. */
    public void remove(Guild guild) {
        if (guild == null) {
            return;
        }
        remove(guild.getId().value());
    }

    /** Drops every member of the guild by id, for callers that no longer hold the aggregate. */
    public void remove(long guildId) {
        Record previous = byGuild.remove(Long.valueOf(guildId));
        if (previous == null) {
            return;
        }
        for (UUID playerId : previous.memberIds) {
            byMember.remove(playerId);
        }
    }

    /** Drops every snapshot; used on disable so a reloaded plugin never serves stale values. */
    public void clear() {
        byMember.clear();
        byGuild.clear();
    }

    /** Immutable shared display snapshot for one guild, or {@code null} when the player has no guild. */
    public Display find(UUID playerId) {
        return playerId == null ? null : byMember.get(playerId);
    }

    /** Snapshot guild level for the player, or {@code 0} when the player has no guild. */
    public int level(UUID playerId) {
        Display display = find(playerId);
        return display == null ? 0 : display.getLevel();
    }

    /** Number of players currently covered by a snapshot; used by tests and diagnostics. */
    public int size() {
        return byMember.size();
    }

    /**
     * Renders a display for an already loaded view without storing it.
     *
     * <p>Primary-thread safety net for the window where the live cache knows a guild that has not been
     * published yet; it never replaces the snapshot map.</p>
     */
    public Display describe(GuildView view) {
        if (view == null) {
            return null;
        }
        String name = GuildChatFormats.translate(view.getName());
        String tag = view.getTagLegacy() == null ? "" : view.getTagLegacy();
        return build(view.getId(), name, view.getNamePlain(), tag, view.getLevel());
    }

    private Display render(Guild guild) {
        String name = LegacyColorCodec.translate(guild.getName().getDisplay());
        return build(guild.getId().value(), name, guild.getName().getPlain(), tag(guild), guild.getLevel());
    }

    /**
     * Effective legacy tag display: the tag model owns the separate tag color, so an explicitly
     * configured color overrides the tag's inline formatting.
     */
    private static String tag(Guild guild) {
        String raw = guild.getTagDisplay();
        return raw == null || raw.isEmpty() ? "" : LegacyColorCodec.translate(raw);
    }

    private Display build(long guildId, String nameDisplay, String namePlain, String tagDisplay, int level) {
        String name = namePrefix + nameDisplay + nameSuffix;
        String tag = tagDisplay == null ? "" : tagDisplay;
        return new Display(guildId, name, namePlain, GuildChatFormats.firstColor(nameDisplay), tag,
                GuildChatFormats.firstColor(tag), GuildChatFormats.chatPrefix(nameFormat, tagFormat, tagEnabled,
                nameDisplay, tag), level);
    }

    private static final class Record {
        private final String key;
        private final Display display;
        private final Set<UUID> memberIds;

        private Record(String key, Display display, Set<UUID> memberIds) {
            this.key = key;
            this.display = display;
            this.memberIds = memberIds == null ? new HashSet<UUID>() : memberIds;
        }
    }

    /** Immutable chat display values shared by all members of one guild. */
    public static final class Display {
        private final long guildId;
        private final String name;
        private final String namePlain;
        private final String nameColor;
        private final String tag;
        private final String tagColor;
        private final String chatPrefix;
        private final int level;

        private Display(long guildId, String name, String namePlain, String nameColor, String tag, String tagColor,
                        String chatPrefix, int level) {
            this.guildId = guildId;
            this.name = name == null ? "" : name;
            this.namePlain = namePlain == null ? "" : namePlain;
            this.nameColor = nameColor == null ? "" : nameColor;
            this.tag = tag == null ? "" : tag;
            this.tagColor = tagColor == null ? "" : tagColor;
            this.chatPrefix = chatPrefix == null ? "" : chatPrefix;
            this.level = level;
        }

        public long getGuildId() { return guildId; }
        /** Guild display name with the configured name prefix/suffix, translated. */
        public String getName() { return name; }
        /** Color-free guild name. */
        public String getNamePlain() { return namePlain; }
        /** First color code of the guild name as {@code §x}, or empty. */
        public String getNameColor() { return nameColor; }
        /** Guild tag display, translated, or empty when the guild has no tag. */
        public String getTag() { return tag; }
        /** First color code of the tag display as {@code §x}, or empty. */
        public String getTagColor() { return tagColor; }
        /** Rendered chat prefix ending with a style reset, or empty when nothing is visible. */
        public String getChatPrefix() { return chatPrefix; }
        public int getLevel() { return level; }

        String key() {
            return guildId + "\u0000" + name + "\u0000" + namePlain + "\u0000" + tag + "\u0000" + level;
        }
    }
}

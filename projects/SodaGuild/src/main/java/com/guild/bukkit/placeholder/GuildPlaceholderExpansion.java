package com.guild.bukkit.placeholder;

import com.guild.bukkit.placeholder.GuildDisplaySnapshots.Display;
import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.EconomyGateway;
import com.guild.bukkit.service.GuildUpgradeRules;
import com.guild.bukkit.service.GuildView;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.util.Locale;
import java.util.UUID;

/**
 * PlaceholderAPI adapter.
 *
 * <p>Chat-facing values are answered from the immutable {@link GuildDisplaySnapshots} entries, so an
 * asynchronous chat plugin only ever calls {@link OfflinePlayer#getUniqueId()} plus one map lookup.
 * Values that need the live aggregate (bank, contributions, MOTD, ...) stay primary-thread only and
 * return an empty string otherwise, exactly as before.</p>
 */
public final class GuildPlaceholderExpansion extends me.clip.placeholderapi.expansion.PlaceholderExpansion {
    private final BukkitGuildService service;
    private final EconomyGateway economy;
    private final GuildUpgradeRules upgradeRules;
    private final GuildDisplaySnapshots displaySnapshots;
    private final String version;

    public GuildPlaceholderExpansion(BukkitGuildService service, EconomyGateway economy, GuildUpgradeRules upgradeRules,
                                     GuildDisplaySnapshots displaySnapshots, String version) {
        if (service == null || economy == null || upgradeRules == null || displaySnapshots == null) {
            throw new NullPointerException("service, economy, upgradeRules and displaySnapshots are required");
        }
        this.service = service;
        this.economy = economy;
        this.upgradeRules = upgradeRules;
        this.displaySnapshots = displaySnapshots;
        this.version = version;
    }

    @Override public String getIdentifier() { return "guild"; }
    @Override public String getAuthor() { return "SodaGuild"; }
    @Override public String getVersion() { return version; }
    @Override public boolean persist() { return true; }

    @Override
    public String onRequest(OfflinePlayer player, String parameter) {
        if (player == null || parameter == null) return "";
        UUID playerId = player.getUniqueId();
        String key = parameter.toLowerCase(Locale.ROOT);
        Display display = displaySnapshots.find(playerId);
        GuildView guild = null;
        if (Bukkit.isPrimaryThread()) {
            guild = service.findByMember(playerId).orElse(null);
            // Safety net for the window where the live cache knows a guild that is not published yet.
            if (display == null && guild != null) display = displaySnapshots.describe(guild);
        }
        if ("has_guild".equals(key) || "is_member".equals(key)) return Boolean.toString(display != null);
        if (display != null) {
            String chatValue = chatPlaceholder(display, key);
            if (chatValue != null) return chatValue;
        }
        // Everything below reads the live aggregate and is therefore primary-thread only.
        if (guild == null) return "";
        GuildView.MemberView member = guild.getMember(playerId);
        if ("experience".equals(key)) return Long.toString(guild.getExperience());
        if ("required_experience".equals(key)) return Long.toString(requiredExperience(guild));
        if ("owner".equals(key)) return ownerName(guild.getOwnerId());
        if ("member_count".equals(key)) return Integer.toString(guild.getMemberCount());
        if ("motd".equals(key)) return GuildChatFormats.translate(guild.getMotd());
        if ("bank_balance".equals(key)) return Long.toString(guild.getBankBalance());
        if ("currency".equals(key)) return economy.currencyName();
        if (member == null) return "";
        if ("role".equals(key)) return member.getRole();
        if ("role_level".equals(key)) return Integer.toString(member.getRoleLevel());
        if ("contribution".equals(key)) return Long.toString(member.getContribution());
        if ("daily_contribution".equals(key)) return Long.toString(member.getDailyContribution());
        if ("joined_time".equals(key)) return Long.toString(member.getJoinedAt().toEpochMilli());
        if ("is_owner".equals(key)) return Boolean.toString(guild.getOwnerId().equals(playerId));
        if ("is_officer".equals(key)) return Boolean.toString(member.getRoleLevel() >= 1);
        if ("title".equals(key)) return member.getTitle();
        if ("title_plain".equals(key)) return member.getTitlePlain();
        return null;
    }

    /** Chat values served from the snapshot; {@code null} means the key is not a chat placeholder. */
    private String chatPlaceholder(Display display, String key) {
        if ("id".equals(key)) return Long.toString(display.getGuildId());
        if ("name".equals(key)) return display.getName();
        if ("name_plain".equals(key)) return display.getNamePlain();
        if ("name_color".equals(key) || "name_colour".equals(key)) return display.getNameColor();
        if ("tag".equals(key)) return display.getTag();
        if ("tag_color".equals(key)) return display.getTagColor();
        if ("chat_prefix".equals(key)) return display.getChatPrefix();
        if ("level".equals(key)) return Integer.toString(display.getLevel());
        return null;
    }

    /** Required threshold for the next level under the same upgrade rules, or zero when ready/capped. */
    private long requiredExperience(GuildView guild) {
        if (guild.getLevel() >= upgradeRules.getMaxLevel()) {
            return 0L;
        }
        long threshold = upgradeRules.requiredExperienceForNextLevel(guild.getLevel());
        return threshold > guild.getExperience() ? threshold : 0L;
    }

    private String ownerName(UUID ownerId) {
        String name = Bukkit.getOfflinePlayer(ownerId).getName();
        return name == null ? ownerId.toString() : name;
    }
}

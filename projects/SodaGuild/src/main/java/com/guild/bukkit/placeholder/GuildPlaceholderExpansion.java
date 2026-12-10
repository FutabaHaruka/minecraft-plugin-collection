package com.guild.bukkit.placeholder;

import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.EconomyGateway;
import com.guild.bukkit.service.GuildUpgradeRules;
import com.guild.bukkit.service.GuildView;
import com.guild.core.LegacyColorCodec;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

/** PlaceholderAPI adapter based on stable service IDs and immutable snapshots. */
public final class GuildPlaceholderExpansion extends PlaceholderExpansion {
    private final BukkitGuildService service;
    private final EconomyGateway economy;
    private final GuildUpgradeRules upgradeRules;
    private final String namePrefix;
    private final String nameSuffix;
    private final String version;

    public GuildPlaceholderExpansion(BukkitGuildService service, EconomyGateway economy, GuildUpgradeRules upgradeRules,
                                     String namePrefix, String nameSuffix, String version) {
        if (service == null || economy == null || upgradeRules == null) {
            throw new NullPointerException("service, economy and upgradeRules are required");
        }
        this.service = service;
        this.economy = economy;
        this.upgradeRules = upgradeRules;
        this.namePrefix = LegacyColorCodec.translate(namePrefix == null ? "" : LegacyColorCodec.normalize(namePrefix));
        this.nameSuffix = LegacyColorCodec.translate(nameSuffix == null ? "" : LegacyColorCodec.normalize(nameSuffix));
        this.version = version;
    }

    @Override public String getIdentifier() { return "guild"; }
    @Override public String getAuthor() { return "SodaGuild"; }
    @Override public String getVersion() { return version; }
    @Override public boolean persist() { return true; }

    @Override
    public String onRequest(OfflinePlayer player, String parameter) {
        // PAPI may be queried by third-party async code. The live Bukkit/service view is main-thread only.
        if (!Bukkit.isPrimaryThread() || player == null || parameter == null) return "";
        GuildView guild = service.findByMember(player.getUniqueId()).orElse(null);
        String key = parameter.toLowerCase(java.util.Locale.ROOT);
        if ("has_guild".equals(key) || "is_member".equals(key)) return Boolean.toString(guild != null);
        if (guild == null) return "";
        GuildView.MemberView member = guild.getMember(player.getUniqueId());
        if ("id".equals(key)) return Long.toString(guild.getId());
        if ("name".equals(key)) return namePrefix + LegacyColorCodec.translate(guild.getName()) + nameSuffix;
        if ("tag".equals(key)) return guild.getTagLegacy();
        if ("tag_color".equals(key)) return firstColor(guild.getTag());
        // Guild has no separately persisted name-color field. The first actual color
        // code in its validated legacy display name is the deterministic fallback.
        if ("name_color".equals(key) || "name_colour".equals(key)) return firstColor(guild.getName());
        if ("level".equals(key)) return Integer.toString(guild.getLevel());
        if ("experience".equals(key)) return Long.toString(guild.getExperience());
        if ("required_experience".equals(key)) return Long.toString(requiredExperience(guild));
        if ("owner".equals(key)) return ownerName(guild.getOwnerId());
        if ("member_count".equals(key)) return Integer.toString(guild.getMemberCount());
        if ("motd".equals(key)) return LegacyColorCodec.translate(guild.getMotd());
        if ("bank_balance".equals(key)) return Long.toString(guild.getBankBalance());
        if ("currency".equals(key)) return economy.currencyName();
        if (member == null) return "";
        if ("role".equals(key)) return member.getRole();
        if ("role_level".equals(key)) return Integer.toString(member.getRoleLevel());
        if ("contribution".equals(key)) return Long.toString(member.getContribution());
        if ("daily_contribution".equals(key)) return Long.toString(member.getDailyContribution());
        if ("joined_time".equals(key)) return Long.toString(member.getJoinedAt().toEpochMilli());
        if ("is_owner".equals(key)) return Boolean.toString(guild.getOwnerId().equals(player.getUniqueId()));
        if ("is_officer".equals(key)) return Boolean.toString(member.getRoleLevel() >= 1);
        if ("title".equals(key)) return member.getTitle();
        if ("title_plain".equals(key)) return member.getTitlePlain();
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

    private String ownerName(java.util.UUID ownerId) {
        String name = org.bukkit.Bukkit.getOfflinePlayer(ownerId).getName();
        return name == null ? ownerId.toString() : name;
    }

    /** Returns a translated color code, never a formatting prefix such as &l. */
    private String firstColor(String value) {
        String normalized = LegacyColorCodec.normalize(value);
        for (int index = 0; index + 1 < normalized.length(); index++) {
            if (normalized.charAt(index) != '&') continue;
            char code = normalized.charAt(++index);
            if ((code >= '0' && code <= '9') || (code >= 'a' && code <= 'f')) {
                return LegacyColorCodec.translate("&" + code);
            }
        }
        return "";
    }
}

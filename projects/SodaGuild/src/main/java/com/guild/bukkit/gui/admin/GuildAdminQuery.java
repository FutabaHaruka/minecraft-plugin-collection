package com.guild.bukkit.gui.admin;

import com.guild.bukkit.service.GuildView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure selection and paging rules for the admin guild list.
 *
 * <p>The list is a server-wide view, so unlike the player browser it also contains
 * non-public guilds. Filtering matches a guild id exactly, an id prefix, or a
 * case-insensitive substring of the plain name; colour codes are never matched.
 * Kept free of Bukkit types so the paging arithmetic can be tested directly.</p>
 */
public final class GuildAdminQuery {
    private GuildAdminQuery() {
    }

    /** One page of guilds matching a free-text query, in the order supplied by the caller. */
    public static List<GuildView> select(List<GuildView> all, String query) {
        List<GuildView> matched = new ArrayList<GuildView>();
        if (all == null || all.isEmpty()) return matched;
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            matched.addAll(all);
            return matched;
        }
        boolean numeric = isNumeric(needle);
        for (GuildView guild : all) {
            if (guild == null) continue;
            if (numeric && Long.toString(guild.getId()).startsWith(needle)) {
                matched.add(guild);
                continue;
            }
            String plain = guild.getNamePlain() == null ? "" : guild.getNamePlain().toLowerCase(Locale.ROOT);
            if (!plain.isEmpty() && plain.contains(needle)) {
                matched.add(guild);
                continue;
            }
            String display = guild.getName() == null ? "" : guild.getName().toLowerCase(Locale.ROOT);
            if (!display.isEmpty() && display.contains(needle)) {
                matched.add(guild);
            }
        }
        return matched;
    }

    public static int pageCount(int total, int perPage) {
        if (total <= 0 || perPage <= 0) return 1;
        return (total + perPage - 1) / perPage;
    }

    public static int clamp(int page, int pages) {
        if (page < 0) return 0;
        if (page >= pages) return Math.max(0, pages - 1);
        return page;
    }

    /** Items on one page; an out-of-range page yields an empty list rather than throwing. */
    public static <T> List<T> slice(List<T> items, int page, int perPage) {
        List<T> pageItems = new ArrayList<T>();
        if (items == null || items.isEmpty() || perPage <= 0 || page < 0) return pageItems;
        int from = page * perPage;
        if (from >= items.size()) return pageItems;
        int to = Math.min(items.size(), from + perPage);
        for (int position = from; position < to; position++) {
            pageItems.add(items.get(position));
        }
        return pageItems;
    }

    /** Visible width of a guild tag, used by callers that pad labels. */
    public static int tagWidth(String tagDisplay) {
        return tagDisplay == null ? 0 : tagDisplay.length();
    }

    private static boolean isNumeric(String value) {
        if (value.isEmpty()) return false;
        for (int position = 0; position < value.length(); position++) {
            if (!Character.isDigit(value.charAt(position))) return false;
        }
        return true;
    }
}

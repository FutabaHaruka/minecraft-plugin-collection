package com.guild.bukkit.gui;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared menu-item builder for every SodaGuild inventory panel. Items carry only
 * presentation; identity and behaviour live in the typed inventory holder, so
 * nothing here is ever parsed back into an action.
 */
public final class GuildGuiIcons {
    /** Builds one button item with an ampersand-formatted name and optional lore lines. */
    public static ItemStack button(Material material, String name, String... lore) {
        return item(material, 1, (short) 0, name, lore);
    }

    /** Builds one button item with an explicit amount, used for page counters and badges. */
    public static ItemStack button(Material material, int amount, String name, String... lore) {
        return item(material, amount, (short) 0, name, lore);
    }

    public static ItemStack item(Material material, int amount, short data, String name, String... lore) {
        ItemStack stack = new ItemStack(material, Math.max(1, Math.min(64, amount)), data);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(color(name));
            if (lore != null && lore.length > 0) {
                List<String> translated = new ArrayList<String>(lore.length);
                for (String line : lore) {
                    translated.add(color(line));
                }
                meta.setLore(translated);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** Placeholder that explains why a page or button is unavailable. */
    public static ItemStack unavailable(String name, String... lore) {
        return item(Material.BARRIER, 1, (short) 0, name, lore);
    }

    public static ItemStack filler() {
        return item(Material.STAINED_GLASS_PANE, 1, (short) 15, " ", new String[0]);
    }

    /** Translates ampersand color codes; a null line becomes an empty string. */
    public static String color(String raw) {
        return raw == null ? "" : ChatColor.translateAlternateColorCodes('&', raw);
    }
}

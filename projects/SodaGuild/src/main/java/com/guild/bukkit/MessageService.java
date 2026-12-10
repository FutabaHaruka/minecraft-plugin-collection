package com.guild.bukkit;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;

import java.text.MessageFormat;

/** Localized Bukkit presentation only; core and persistence never depend on Bukkit text. */
public final class MessageService {
    private final YamlConfiguration messages;

    public MessageService(YamlConfiguration messages) {
        this.messages = messages;
    }

    public String get(String key, Object... arguments) {
        String raw = messages.getString(key, "&c缺少语言条目: " + key);
        return ChatColor.translateAlternateColorCodes('&', MessageFormat.format(raw, arguments));
    }

    public void send(CommandSender sender, String key, Object... arguments) {
        sender.sendMessage(get(key, arguments));
    }
}

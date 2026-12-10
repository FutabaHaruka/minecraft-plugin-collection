package com.guild.bukkit;

import org.bukkit.plugin.java.JavaPlugin;

/** Main-thread feature-switch facade for optional Guild surfaces. */
public final class GuildFeatures {
    public enum Feature {
        BANK("bank-enabled"),
        CHAT("chat-enabled"),
        MOTD("motd-enabled"),
        TAG("tag-enabled"),
        NICKNAME("nickname-enabled"),
        NOTIFICATION("notification-enabled"),
        GUI("gui-enabled");

        private final String configKey;
        Feature(String configKey) { this.configKey = configKey; }
        String configKey() { return configKey; }
    }

    private final JavaPlugin plugin;

    public GuildFeatures(JavaPlugin plugin) {
        if (plugin == null) {
            throw new NullPointerException("plugin");
        }
        this.plugin = plugin;
    }

    /** Must be called only from the Bukkit primary thread. */
    public boolean isEnabled(Feature feature) {
        if (feature == null) {
            throw new NullPointerException("feature");
        }
        return plugin.getConfig().getBoolean("features." + feature.configKey(), true);
    }

    public boolean isBankEnabled() { return isEnabled(Feature.BANK); }
    public boolean isChatEnabled() { return isEnabled(Feature.CHAT); }
    public boolean isMotdEnabled() { return isEnabled(Feature.MOTD); }
    public boolean isTagEnabled() { return isEnabled(Feature.TAG); }
    public boolean isNicknameEnabled() { return isEnabled(Feature.NICKNAME); }
    public boolean isNotificationEnabled() { return isEnabled(Feature.NOTIFICATION); }
    public boolean isGuiEnabled() { return isEnabled(Feature.GUI); }
}

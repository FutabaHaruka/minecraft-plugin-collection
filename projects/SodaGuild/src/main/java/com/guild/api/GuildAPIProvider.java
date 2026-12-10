package com.guild.api;

/** Stable provider used by older Bukkit add-ons without leaking mutable internal state. */
public final class GuildAPIProvider {
    private static volatile GuildAPI api;

    private GuildAPIProvider() { }

    public static GuildAPI getAPI() {
        GuildAPI current = api;
        if (current == null) throw new IllegalStateException("Guild API is not available; is Guild enabled?");
        return current;
    }

    public static GuildAPI getInstance() { return getAPI(); }

    public static boolean isAvailable() { return api != null; }

    public static void register(GuildAPI implementation) {
        if (implementation == null) throw new NullPointerException("implementation");
        api = implementation;
    }

    public static void unregister(GuildAPI implementation) {
        if (api == implementation) api = null;
    }
}

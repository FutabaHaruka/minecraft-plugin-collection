package com.guild.bukkit.service;

/** Lifecycle boundary for a Bukkit-side storage implementation. */
public interface GuildStorage extends AutoCloseable {
    void open() throws Exception;

    void flush() throws Exception;

    @Override
    void close() throws Exception;
}

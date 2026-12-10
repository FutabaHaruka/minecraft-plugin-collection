package com.guild.bukkit.activity;

/**
 * Clock indirection. Online time is measured with {@link #nanoTime()} (monotonic, immune to wall
 * clock corrections) while calendar days come from {@link #currentTimeMillis()}.
 */
public interface TimeSource {
    long nanoTime();

    long currentTimeMillis();
}

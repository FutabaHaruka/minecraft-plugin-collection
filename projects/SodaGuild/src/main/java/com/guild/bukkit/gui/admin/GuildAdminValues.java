package com.guild.bukkit.gui.admin;

/**
 * Pure parsing and bounds rules for the values an administrator types into the panel.
 *
 * <p>A panel input is untrusted text: it may be empty, negative, non-numeric, or far
 * outside the configured level ceiling. Every accessor therefore returns
 * {@code null} for a rejected value and the caller reports the reason, so no
 * unvalidated number ever reaches an audited write. Arithmetic saturates instead of
 * overflowing, and experience never becomes negative.</p>
 */
public final class GuildAdminValues {
    private GuildAdminValues() {
    }

    /** Absolute level, accepted only within {@code [minLevel, maxLevel]}. */
    public static Integer parseLevel(String text, int minLevel, int maxLevel) {
        Long parsed = parseLong(text);
        if (parsed == null) return null;
        if (parsed.longValue() < minLevel || parsed.longValue() > maxLevel) return null;
        return Integer.valueOf(parsed.intValue());
    }

    /** Absolute experience, accepted only when non-negative. */
    public static Long parseExperience(String text) {
        Long parsed = parseLong(text);
        if (parsed == null || parsed.longValue() < 0L) return null;
        return parsed;
    }

    /** Signed experience delta; zero is rejected because it changes nothing. */
    public static Long parseDelta(String text) {
        Long parsed = parseLong(text);
        if (parsed == null || parsed.longValue() == 0L) return null;
        return parsed;
    }

    /** Absolute guild id, accepted only when positive. */
    public static Long parseGuildId(String text) {
        Long parsed = parseLong(text);
        if (parsed == null || parsed.longValue() <= 0L) return null;
        return parsed;
    }

    /** Non-negative experience after applying a signed delta, clamped at {@code [0, Long.MAX_VALUE]}. */
    public static long applyDelta(long current, long delta) {
        long base = current < 0L ? 0L : current;
        long sum;
        try {
            sum = Math.addExact(base, delta);
        } catch (ArithmeticException overflow) {
            return delta > 0L ? Long.MAX_VALUE : 0L;
        }
        return sum < 0L ? 0L : sum;
    }

    /** Trims and accepts an optional leading sign followed by digits only. */
    public static Long parseLong(String text) {
        if (text == null) return null;
        String value = text.trim();
        if (value.isEmpty()) return null;
        int start = value.charAt(0) == '-' || value.charAt(0) == '+' ? 1 : 0;
        if (start >= value.length()) return null;
        for (int position = start; position < value.length(); position++) {
            if (!Character.isDigit(value.charAt(position))) return null;
        }
        try {
            return Long.valueOf(Long.parseLong(value));
        } catch (NumberFormatException outOfRange) {
            return null;
        }
    }
}

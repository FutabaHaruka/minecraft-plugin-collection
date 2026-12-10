package com.guild.core;

import java.util.Locale;

/**
 * Strict codec for the legacy ampersand color syntax used by Minecraft text.
 * Input always uses '&' and output for Bukkit uses the section sign.
 */
public final class LegacyColorCodec {
    public static final char LEGACY_MARKER = '&';
    public static final char SECTION_MARKER = '\u00a7';
    /** The 16 Minecraft color codes, in code order. */
    public static final String COLORS = "0123456789abcdef";
    private static final String CODES = COLORS + "klmnor";
    private static final String[] BUKKIT_COLOR_NAMES = {
            "BLACK", "DARK_BLUE", "DARK_GREEN", "DARK_AQUA", "DARK_RED", "DARK_PURPLE", "GOLD", "GRAY",
            "DARK_GRAY", "BLUE", "GREEN", "AQUA", "RED", "LIGHT_PURPLE", "YELLOW", "WHITE"
    };

    private LegacyColorCodec() {
    }

    public static boolean isSingleColor(String value) {
        return value != null && value.length() == 2 && value.charAt(0) == LEGACY_MARKER
                && COLORS.indexOf(Character.toLowerCase(value.charAt(1))) >= 0;
    }

    /** Returns a canonical color for a historic database value, or empty if it cannot be read. */
    static String readStoredColor(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String color = value.trim();
        if (color.length() == 2 && color.charAt(0) == SECTION_MARKER) {
            color = LEGACY_MARKER + color.substring(1);
        }
        if (isSingleColor(color)) {
            return color.toLowerCase(Locale.ROOT);
        }
        for (int index = 0; index < BUKKIT_COLOR_NAMES.length; index++) {
            if (BUKKIT_COLOR_NAMES[index].equalsIgnoreCase(color)) {
                return "&" + COLORS.charAt(index);
            }
        }
        return "";
    }

    /** Validates input and returns it with color code letters lower-cased. */
    public static String normalize(String text) {
        if (text == null) {
            throw new IllegalArgumentException("Text must not be null");
        }

        StringBuilder normalized = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (character == SECTION_MARKER) {
                throw new IllegalArgumentException("Section-sign formatting is not accepted; use '&' codes");
            }
            if (Character.isISOControl(character)) {
                throw new IllegalArgumentException("Control characters are not permitted");
            }
            if (character == LEGACY_MARKER) {
                if (++index >= text.length()) {
                    throw new IllegalArgumentException("Color marker must be followed by a valid color code");
                }
                char code = Character.toLowerCase(text.charAt(index));
                if (!isCode(code)) {
                    throw new IllegalArgumentException("Invalid legacy color code: " + text.charAt(index));
                }
                normalized.append(LEGACY_MARKER).append(code);
            } else {
                normalized.append(character);
            }
        }
        return normalized.toString();
    }

    public static void validate(String text) {
        normalize(text);
    }

    public static boolean isValid(String text) {
        try {
            normalize(text);
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    /** Converts validated ampersand formatting to Bukkit's section-sign format. */
    public static String translate(String text) {
        String normalized = normalize(text);
        StringBuilder translated = new StringBuilder(normalized.length());
        for (int index = 0; index < normalized.length(); index++) {
            char character = normalized.charAt(index);
            if (character == LEGACY_MARKER) {
                translated.append(SECTION_MARKER).append(normalized.charAt(++index));
            } else {
                translated.append(character);
            }
        }
        return translated.toString();
    }

    /** Removes all validated formatting codes while preserving visible text. */
    public static String strip(String text) {
        String normalized = normalize(text);
        StringBuilder plain = new StringBuilder(normalized.length());
        for (int index = 0; index < normalized.length(); index++) {
            char character = normalized.charAt(index);
            if (character == LEGACY_MARKER) {
                index++;
            } else {
                plain.append(character);
            }
        }
        return plain.toString();
    }

    /** Counts visible Unicode code points, not UTF-16 chars. */
    public static int visibleLength(String text) {
        String normalized = normalize(text);
        int length = 0;
        for (int index = 0; index < normalized.length();) {
            if (normalized.charAt(index) == LEGACY_MARKER) {
                index += 2;
                continue;
            }
            int codePoint = normalized.codePointAt(index);
            length++;
            index += Character.charCount(codePoint);
        }
        return length;
    }

    public static int visibleCodePointLength(String text) {
        return visibleLength(text);
    }

    private static boolean isCode(char code) {
        return CODES.indexOf(code) >= 0;
    }
}

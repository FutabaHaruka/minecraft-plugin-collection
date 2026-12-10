package com.guild.bukkit.service;

import com.guild.core.LegacyColorCodec;

/**
 * Renders one trusted administrator command template from buff.yml. Substitution is single pass:
 * inserted values are never scanned again, so a guild literally named {@code %player%} cannot
 * introduce another placeholder, and player-controlled text is stripped of colour codes and
 * control characters before it reaches the console dispatcher.
 */
final class BuffCommandTemplate {
    private static final String PLAYER = "%player%";
    private static final String GUILD = "%guild%";
    private static final String LEVEL = "%level%";

    private BuffCommandTemplate() {
    }

    static String render(String template, String playerName, String guildName, int level) {
        if (template == null) {
            throw new NullPointerException("template");
        }
        StringBuilder result = new StringBuilder(template.length() + 16);
        int index = 0;
        while (index < template.length()) {
            char character = template.charAt(index);
            if (character != '%') {
                result.append(character);
                index++;
                continue;
            }
            if (template.startsWith(PLAYER, index)) {
                result.append(sanitize(playerName));
                index += PLAYER.length();
            } else if (template.startsWith(GUILD, index)) {
                result.append(sanitize(guildName));
                index += GUILD.length();
            } else if (template.startsWith(LEVEL, index)) {
                result.append(level);
                index += LEVEL.length();
            } else {
                result.append(character);
                index++;
            }
        }
        String rendered = result.toString().trim();
        return rendered.startsWith("/") ? rendered.substring(1) : rendered;
    }

    /**
     * Colour codes and control characters cannot escape into a console command. This never throws:
     * hostile input is reduced to printable text in one pass.
     */
    static String sanitize(String value) {
        if (value == null || value.length() == 0) {
            return "";
        }
        StringBuilder safe = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character == LegacyColorCodec.LEGACY_MARKER || character == LegacyColorCodec.SECTION_MARKER) {
                if (index + 1 < value.length() && isFormatCode(value.charAt(index + 1))) {
                    index++;
                    continue;
                }
            }
            if (character < ' ' || character == '\u007f') {
                continue;
            }
            safe.append(character);
        }
        return safe.toString();
    }

    private static boolean isFormatCode(char code) {
        return "0123456789abcdefklmnor".indexOf(Character.toLowerCase(code)) >= 0;
    }
}

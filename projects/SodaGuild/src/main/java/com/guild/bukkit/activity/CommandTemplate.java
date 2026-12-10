package com.guild.bukkit.activity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * A validated console command template for {@code COMMAND} rewards.
 *
 * <p>Only the four documented placeholders are accepted; anything else is rejected while the
 * configuration is parsed, so a typo can never reach a live dispatch. Rendering is a single pass,
 * so a substituted player name that happens to contain {@code %tier%} is never expanded again.
 */
public final class CommandTemplate {
    private static final String PLAYER = "player";
    private static final String UUID_KEY = "uuid";
    private static final String TIER = "tier";
    private static final String GUILD_ID = "guild_id";
    private static final Set<String> SUPPORTED = Collections.unmodifiableSet(
            new java.util.LinkedHashSet<String>(java.util.Arrays.asList(PLAYER, UUID_KEY, TIER, GUILD_ID)));

    /** One literal chunk or one placeholder reference. */
    private static final class Part {
        private final String literal;
        private final String placeholder;

        private Part(String literal, String placeholder) {
            this.literal = literal;
            this.placeholder = placeholder;
        }
    }

    private final String template;
    private final List<Part> parts;

    private CommandTemplate(String template, List<Part> parts) {
        this.template = template;
        this.parts = Collections.unmodifiableList(parts);
    }

    /**
     * Parses a template, rejecting unsupported placeholders.
     *
     * @throws IllegalArgumentException when the template is blank or uses an unknown placeholder
     */
    public static CommandTemplate parse(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("command 不能为空");
        }
        String template = raw.trim();
        if (template.length() == 0) {
            throw new IllegalArgumentException("command 不能为空");
        }
        List<Part> parts = new ArrayList<Part>();
        StringBuilder literal = new StringBuilder();
        int index = 0;
        while (index < template.length()) {
            char current = template.charAt(index);
            if (current != '%') {
                literal.append(current);
                index++;
                continue;
            }
            int closing = template.indexOf('%', index + 1);
            if (closing < 0) {
                // A trailing percent sign cannot start a placeholder; keep it as literal text.
                literal.append(template.substring(index));
                break;
            }
            String token = template.substring(index + 1, closing).toLowerCase(Locale.ROOT);
            if (!SUPPORTED.contains(token)) {
                throw new IllegalArgumentException("command 模板包含不支持的占位符 %" + token
                        + "%，仅支持 %player%、%uuid%、%tier%、%guild_id%");
            }
            if (literal.length() > 0) {
                parts.add(new Part(literal.toString(), null));
                literal.setLength(0);
            }
            parts.add(new Part(null, token));
            index = closing + 1;
        }
        if (literal.length() > 0) {
            parts.add(new Part(literal.toString(), null));
        }
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("command 不能为空");
        }
        return new CommandTemplate(template, parts);
    }

    /** Renders every placeholder in one pass; the arguments are never re-scanned. */
    public String render(String playerName, UUID playerId, int tier, long guildId) {
        StringBuilder rendered = new StringBuilder(template.length() + 16);
        for (Part part : parts) {
            if (part.literal != null) {
                rendered.append(part.literal);
                continue;
            }
            if (PLAYER.equals(part.placeholder)) {
                rendered.append(playerName == null ? "" : playerName);
            } else if (UUID_KEY.equals(part.placeholder)) {
                rendered.append(playerId == null ? "" : playerId.toString());
            } else if (TIER.equals(part.placeholder)) {
                rendered.append(tier);
            } else {
                rendered.append(guildId);
            }
        }
        return rendered.toString();
    }

    /** The original, trimmed template text. */
    public String getRaw() {
        return template;
    }

    @Override
    public String toString() {
        return template;
    }
}

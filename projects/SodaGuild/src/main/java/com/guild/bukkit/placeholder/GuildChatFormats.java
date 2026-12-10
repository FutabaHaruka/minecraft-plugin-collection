package com.guild.bukkit.placeholder;

/**
 * Pure, side-effect free rendering for the guild chat display strings.
 *
 * <p>Every method is safe to call from any thread: no Bukkit API, no I/O, no shared mutable state.
 * Templates use the legacy ampersand syntax and the {@code {name}} / {@code {tag}} tokens. Token
 * expansion is a single left-to-right pass, so a substituted value can never introduce a token that
 * would be expanded again.</p>
 */
public final class GuildChatFormats {
    public static final String NAME_TOKEN = "name";
    public static final String TAG_TOKEN = "tag";
    public static final char LEGACY_MARKER = '&';
    public static final char SECTION_MARKER = '\u00a7';
    public static final String RESET = "\u00a7r";
    private static final String CODES = "0123456789abcdefklmnor";
    private static final String COLOR_CODES = "0123456789abcdef";

    private GuildChatFormats() {
    }

    /**
     * Renders the chat prefix from the configured name/tag templates.
     *
     * <p>The tag template is used only when tags are enabled and the tag has visible text; otherwise the
     * name template is used, which keeps the prefix blank for a guild without a usable tag block instead of
     * emitting an empty bracket pair. A non-blank result always ends with a style reset so that the
     * following chat line keeps its own formatting.</p>
     *
     * @param nameFormat legacy-format template for the name block, may be {@code null}
     * @param tagFormat  legacy-format template for the tag block, may be {@code null}
     * @param tagEnabled whether the tag feature is enabled
     * @param nameDisplay already translated ({@code §}) guild display name
     * @param tagDisplay  already translated ({@code §}) guild tag display, may be {@code null}
     * @return the translated prefix ending with a reset, or an empty string when nothing is visible
     */
    public static String chatPrefix(String nameFormat, String tagFormat, boolean tagEnabled,
                                    String nameDisplay, String tagDisplay) {
        String tag = tagDisplay == null ? "" : tagDisplay;
        String template = tagEnabled && hasVisibleText(tag) ? tagFormat : nameFormat;
        String rendered = expand(template, nameDisplay, tag);
        if (!hasVisibleText(rendered)) {
            return "";
        }
        return rendered.endsWith(RESET) ? rendered : rendered + RESET;
    }

    /**
     * Expands {@code {name}} / {@code {tag}} and translates ampersand color codes in one pass.
     *
     * <p>Substituted values are inserted verbatim and never re-scanned, so they must already be in their
     * final form (translated section-sign text). This is what makes expansion non-recursive: a guild name
     * that contains a literal token cannot trigger a second expansion.</p>
     *
     * <p>Unknown tokens and unknown color codes are kept verbatim so a typo in the configuration shows up
     * instead of silently deleting text.</p>
     */
    public static String expand(String template, String nameValue, String tagValue) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        String name = nameValue == null ? "" : nameValue;
        String tag = tagValue == null ? "" : tagValue;
        StringBuilder result = new StringBuilder(template.length() + name.length() + tag.length());
        int index = 0;
        while (index < template.length()) {
            char character = template.charAt(index);
            if (character == LEGACY_MARKER && index + 1 < template.length()
                    && isCode(Character.toLowerCase(template.charAt(index + 1)))) {
                result.append(SECTION_MARKER).append(Character.toLowerCase(template.charAt(index + 1)));
                index += 2;
                continue;
            }
            if (character == '{') {
                int end = template.indexOf('}', index + 1);
                if (end > index) {
                    String token = template.substring(index + 1, end);
                    if (NAME_TOKEN.equals(token)) {
                        result.append(name);
                        index = end + 1;
                        continue;
                    }
                    if (TAG_TOKEN.equals(token)) {
                        result.append(tag);
                        index = end + 1;
                        continue;
                    }
                }
            }
            result.append(character);
            index++;
        }
        return result.toString();
    }

    /** Lenient ampersand translation; invalid codes are preserved instead of throwing. */
    public static String translate(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder result = new StringBuilder(text.length());
        int index = 0;
        while (index < text.length()) {
            char character = text.charAt(index);
            if (character == SECTION_MARKER) {
                // Config text must not inject section signs directly; drop the marker but keep the code.
                if (index + 1 < text.length() && isCode(Character.toLowerCase(text.charAt(index + 1)))) {
                    result.append(SECTION_MARKER).append(Character.toLowerCase(text.charAt(index + 1)));
                    index += 2;
                    continue;
                }
                index++;
                continue;
            }
            if (character == LEGACY_MARKER && index + 1 < text.length()
                    && isCode(Character.toLowerCase(text.charAt(index + 1)))) {
                result.append(SECTION_MARKER).append(Character.toLowerCase(text.charAt(index + 1)));
                index += 2;
                continue;
            }
            result.append(character);
            index++;
        }
        return result.toString();
    }

    /** True when the text has at least one character that is neither formatting nor whitespace. */
    public static boolean hasVisibleText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int index = 0;
        while (index < text.length()) {
            char character = text.charAt(index);
            if (character == SECTION_MARKER || character == LEGACY_MARKER) {
                if (index + 1 < text.length() && isCode(Character.toLowerCase(text.charAt(index + 1)))) {
                    index += 2;
                    continue;
                }
                index++;
                continue;
            }
            if (!Character.isWhitespace(character) && !Character.isSpaceChar(character)) {
                return true;
            }
            index++;
        }
        return false;
    }

    /** Returns the first real color code of the text as a translated code, never a style such as §l. */
    public static String firstColor(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        int index = 0;
        while (index + 1 < text.length()) {
            char character = text.charAt(index);
            if (character == SECTION_MARKER || character == LEGACY_MARKER) {
                char code = Character.toLowerCase(text.charAt(index + 1));
                if (COLOR_CODES.indexOf(code) >= 0) {
                    return SECTION_MARKER + String.valueOf(code);
                }
                index += 2;
                continue;
            }
            index++;
        }
        return "";
    }

    private static boolean isCode(char code) {
        return CODES.indexOf(code) >= 0;
    }
}

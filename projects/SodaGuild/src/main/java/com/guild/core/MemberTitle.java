package com.guild.core;

import java.text.Normalizer;

/** Immutable optional member title and its formatting prefix. */
public final class MemberTitle {
    public static final int MAX_VISIBLE_LENGTH = 32;
    private static final MemberTitle DEFAULT = new MemberTitle(null, "", true);

    private final String customText;
    private final String formatting;

    public MemberTitle(String customText) {
        this(customText, "");
    }

    public MemberTitle(String customText, String formatting) {
        this(customText, formatting, false);
    }

    private MemberTitle(String customText, String formatting, boolean trusted) {
        this.customText = trusted ? customText : normalizeText(customText);
        this.formatting = trusted ? formatting : normalizeFormatting(formatting);
    }

    public static MemberTitle of(String customText) {
        return new MemberTitle(customText);
    }

    public static MemberTitle of(String customText, String formatting) {
        return new MemberTitle(customText, formatting);
    }

    public static MemberTitle defaultTitle() {
        return DEFAULT;
    }

    public static MemberTitle clear() {
        return DEFAULT;
    }

    public boolean isDefault() {
        return customText == null && formatting.length() == 0;
    }

    public boolean hasCustomText() {
        return customText != null;
    }

    public String getCustomText() {
        return customText;
    }

    public String getText() {
        return customText;
    }

    /** Returns ampersand formatting codes only. */
    public String getFormatting() {
        return formatting;
    }

    public String getFormat() {
        return formatting;
    }

    public MemberTitle withText(String text) {
        return new MemberTitle(text, formatting);
    }

    public MemberTitle withFormatting(String format) {
        return new MemberTitle(customText, format);
    }

    public MemberTitle cleared() {
        return DEFAULT;
    }

    /** Renders the title for legacy Bukkit APIs, falling back to the role title. */
    public String renderLegacy(GuildRole fallbackRole) {
        if (fallbackRole == null) {
            throw new NullPointerException("fallbackRole");
        }
        String text = customText == null ? fallbackRole.getDefaultTitle() : customText;
        return LegacyColorCodec.translate(formatting + text);
    }

    public String toLegacyText(GuildRole fallbackRole) {
        return renderLegacy(fallbackRole);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof MemberTitle)) {
            return false;
        }
        MemberTitle title = (MemberTitle) other;
        return equal(customText, title.customText) && formatting.equals(title.formatting);
    }

    @Override
    public int hashCode() {
        return 31 * (customText == null ? 0 : customText.hashCode()) + formatting.hashCode();
    }

    private static String normalizeText(String text) {
        if (text == null) {
            return null;
        }
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC);
        normalized = LegacyColorCodec.normalize(normalized);
        String plain = LegacyColorCodec.strip(normalized);
        if (plain.trim().length() == 0) {
            return null;
        }
        if (LegacyColorCodec.visibleLength(normalized) > MAX_VISIBLE_LENGTH) {
            throw new IllegalArgumentException("Member title must be at most " + MAX_VISIBLE_LENGTH + " visible characters");
        }
        return normalized;
    }

    private static String normalizeFormatting(String format) {
        if (format == null || format.length() == 0) {
            return "";
        }
        String normalized = LegacyColorCodec.normalize(Normalizer.normalize(format, Normalizer.Form.NFKC));
        if (LegacyColorCodec.visibleLength(normalized) != 0) {
            throw new IllegalArgumentException("Title formatting may only contain legacy color codes");
        }
        return normalized;
    }

    private static boolean equal(Object left, Object right) {
        return left == right || (left != null && left.equals(right));
    }
}

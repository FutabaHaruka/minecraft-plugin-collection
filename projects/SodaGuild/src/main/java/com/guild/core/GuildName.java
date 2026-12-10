package com.guild.core;

import java.text.Normalizer;
import java.util.Locale;

/** Validated guild display name plus its color-free, case-folded lookup key. */
public final class GuildName {
    public static final int MIN_VISIBLE_LENGTH = 1;
    public static final int MAX_VISIBLE_LENGTH = 32;

    private final String display;
    private final String plain;
    private final String normalized;

    public GuildName(String rawName) {
        this.display = normalizeDisplay(rawName);
        this.plain = LegacyColorCodec.strip(display);
        int visibleLength = LegacyColorCodec.visibleLength(display);
        if (visibleLength < MIN_VISIBLE_LENGTH) {
            throw new NameValidationException("Guild name must contain visible text");
        }
        if (visibleLength > MAX_VISIBLE_LENGTH) {
            throw new NameValidationException("Guild name must be at most " + MAX_VISIBLE_LENGTH + " visible characters");
        }
        this.normalized = Normalizer.normalize(plain, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    public static GuildName of(String rawName) {
        return new GuildName(rawName);
    }

    public String getDisplay() {
        return display;
    }

    public String display() {
        return display;
    }

    /** Color-free canonical display text. */
    public String getPlain() {
        return plain;
    }

    public String plain() {
        return plain;
    }

    /** Color-free case-insensitive lookup key. */
    public String getNormalized() {
        return normalized;
    }

    public String normalized() {
        return normalized;
    }

    public String toLegacyText() {
        return LegacyColorCodec.translate(display);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof GuildName && normalized.equals(((GuildName) other).normalized);
    }

    @Override
    public int hashCode() {
        return normalized.hashCode();
    }

    @Override
    public String toString() {
        return display;
    }

    private static String normalizeDisplay(String rawName) {
        if (rawName == null) {
            throw new NameValidationException("Guild name must not be null");
        }

        final String nfkc = Normalizer.normalize(rawName, Normalizer.Form.NFKC);
        try {
            LegacyColorCodec.normalize(nfkc);
        } catch (IllegalArgumentException exception) {
            throw new NameValidationException("Invalid guild name: " + exception.getMessage(), exception);
        }

        StringBuilder result = new StringBuilder(nfkc.length());
        StringBuilder pendingFormatting = new StringBuilder();
        boolean sawVisibleCharacter = false;
        boolean pendingSpace = false;
        for (int index = 0; index < nfkc.length();) {
            char character = nfkc.charAt(index);
            if (character == LegacyColorCodec.LEGACY_MARKER) {
                pendingFormatting.append(character).append(Character.toLowerCase(nfkc.charAt(index + 1)));
                index += 2;
                continue;
            }

            int codePoint = nfkc.codePointAt(index);
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                if (sawVisibleCharacter) {
                    pendingSpace = true;
                }
            } else {
                if (pendingSpace) {
                    result.append(' ');
                    pendingSpace = false;
                }
                result.append(pendingFormatting);
                pendingFormatting.setLength(0);
                result.appendCodePoint(codePoint);
                sawVisibleCharacter = true;
            }
            index += Character.charCount(codePoint);
        }
        return result.toString();
    }
}

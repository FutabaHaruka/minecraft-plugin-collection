package com.guild.bukkit.service;

import com.guild.core.Guild;
import com.guild.core.GuildName;
import com.guild.core.LegacyColorCodec;
import com.guild.core.MemberTitle;

import java.text.Normalizer;

/**
 * Server-configured limits for player-supplied guild text.
 *
 * <p>Core value objects retain their own fixed safety limits so persisted data and
 * migration remain independent from a server's current presentation policy.</p>
 */
public final class GuildValidationPolicy {
    private final int minNameLength;
    private final int maxNameLength;
    private final int maxTitleLength;
    private final int maxTagLength;

    public GuildValidationPolicy(int minNameLength, int maxNameLength, int maxTitleLength, int maxTagLength) {
        if (minNameLength < GuildName.MIN_VISIBLE_LENGTH || minNameLength > GuildName.MAX_VISIBLE_LENGTH) {
            throw new IllegalArgumentException("guild.min-name-length must be between "
                    + GuildName.MIN_VISIBLE_LENGTH + " and " + GuildName.MAX_VISIBLE_LENGTH);
        }
        if (maxNameLength < minNameLength || maxNameLength > GuildName.MAX_VISIBLE_LENGTH) {
            throw new IllegalArgumentException("guild.max-name-length must be between " + minNameLength
                    + " and " + GuildName.MAX_VISIBLE_LENGTH);
        }
        if (maxTitleLength < 1 || maxTitleLength > MemberTitle.MAX_VISIBLE_LENGTH) {
            throw new IllegalArgumentException("guild.max-title-length must be between 1 and " + MemberTitle.MAX_VISIBLE_LENGTH);
        }
        if (maxTagLength < 0 || maxTagLength > Guild.MAX_TAG_VISIBLE_LENGTH) {
            throw new IllegalArgumentException("guild.max-tag-length must be between 0 and " + Guild.MAX_TAG_VISIBLE_LENGTH);
        }
        this.minNameLength = minNameLength;
        this.maxNameLength = maxNameLength;
        this.maxTitleLength = maxTitleLength;
        this.maxTagLength = maxTagLength;
    }

    public static GuildValidationPolicy coreLimits() {
        return new GuildValidationPolicy(GuildName.MIN_VISIBLE_LENGTH, GuildName.MAX_VISIBLE_LENGTH,
                MemberTitle.MAX_VISIBLE_LENGTH, Guild.MAX_TAG_VISIBLE_LENGTH);
    }

    public void validateGuildName(GuildName name) {
        if (name == null) {
            throw new NullPointerException("name");
        }
        int length = LegacyColorCodec.visibleLength(name.getDisplay());
        if (length < minNameLength || length > maxNameLength) {
            throw new GuildServiceException("公会名称长度必须在 " + minNameLength + " 到 " + maxNameLength + " 个可见字符之间。");
        }
    }

    public void validateTitle(MemberTitle title) {
        if (title == null) {
            throw new NullPointerException("title");
        }
        if (!title.hasCustomText()) {
            return;
        }
        validateMaximum(title.getCustomText(), maxTitleLength, "称号");
    }

    public void validateTag(String tag) {
        validateMaximum(tag, maxTagLength, "标签");
    }

    private static void validateMaximum(String value, int maximum, String label) {
        String normalized = LegacyColorCodec.normalize(Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKC));
        int length = LegacyColorCodec.visibleLength(normalized);
        if (length > maximum) {
            throw new GuildServiceException(label + "长度不能超过 " + maximum + " 个可见字符。");
        }
    }
}

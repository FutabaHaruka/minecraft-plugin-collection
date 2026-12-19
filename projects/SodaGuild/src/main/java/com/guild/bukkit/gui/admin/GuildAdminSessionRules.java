package com.guild.bukkit.gui.admin;

/**
 * Pure page-freshness rules shared by every admin write path.
 *
 * <p>A page records the guild's committed {@code updated_at} at render time. That value,
 * never a fresh read at submit time, is what accompanies every audited call. A guild
 * that no longer exists, or one whose committed version moved on since the page was
 * rendered, is rejected and the page is refreshed instead of overwriting the newer
 * change.</p>
 *
 * <p>Kept free of Bukkit types so the rejection rules can be pinned by plain unit tests:
 * the panel is the only caller and it always supplies released-for-input semantics —
 * the inventory is closed before chat text is collected, so the Page-check that older
 * code used to require at delivery time is deliberately absent here.</p>
 */
public final class GuildAdminSessionRules {
    private GuildAdminSessionRules() {
    }

    /** Render-time version of a guild, or 0 when the guild (or its timestamps) cannot be read. */
    public static long renderedVersion(GuildAdminGateway.Timestamps stamps) {
        return stamps == null ? 0L : stamps.getUpdatedAt();
    }

    /** True only when the guild still exists and its committed version equals the page's version. */
    public static boolean matchesVersion(GuildAdminGateway.Timestamps current, long pageVersion) {
        return current != null && current.getUpdatedAt() == pageVersion;
    }

    /**
     * Why a chat-input edit session must be refused, or null when it may proceed.
     *
     * <p>Ordered so the most actionable reason wins: a revoked permission is reported as
     * such (never silently), a vanished guild routes back to the list, and a stale page
     * refreshes for re-review.</p>
     */
    public static Rejection checkEditSession(boolean canEdit, boolean guildExists, boolean versionMatches) {
        if (!canEdit) return Rejection.NO_PERMISSION;
        if (!guildExists) return Rejection.NOT_FOUND;
        if (!versionMatches) return Rejection.STALE;
        return null;
    }

    /** Kind of refusal for one guarded edit-session check. */
    public enum Rejection {
        /** {@code guild.admin.edit} was revoked after the prompt opened. */
        NO_PERMISSION,
        /** The guild no longer exists. */
        NOT_FOUND,
        /** The page was rendered from an older committed version. */
        STALE
    }
}

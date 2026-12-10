package com.guild.persistence;

import java.nio.file.Path;

/** Result of a one-way legacy v3 conversion attempt. */
public final class MigrationReport {
    private final boolean applied;
    private final boolean alreadyCurrent;
    private final long guildCount;
    private final long memberCount;
    private final long permissionCount;
    private final long bankCount;
    private final long playerSettingsCount;
    private final Path backupPath;
    private final String backupSha256;
    private final long legacyOnlyPermissionCount;

    public MigrationReport(boolean applied, boolean alreadyCurrent, long guildCount, long memberCount, long permissionCount,
                           long bankCount, long playerSettingsCount, Path backupPath, String backupSha256) {
        this(applied, alreadyCurrent, guildCount, memberCount, permissionCount, bankCount, playerSettingsCount, backupPath, backupSha256, 0L);
    }

    public MigrationReport(boolean applied, boolean alreadyCurrent, long guildCount, long memberCount, long permissionCount,
                           long bankCount, long playerSettingsCount, Path backupPath, String backupSha256, long legacyOnlyPermissionCount) {
        this.applied = applied; this.alreadyCurrent = alreadyCurrent; this.guildCount = guildCount; this.memberCount = memberCount;
        this.permissionCount = permissionCount; this.bankCount = bankCount; this.playerSettingsCount = playerSettingsCount;
        this.backupPath = backupPath; this.backupSha256 = backupSha256;
        this.legacyOnlyPermissionCount = legacyOnlyPermissionCount;
    }
    public boolean isApplied() { return applied; }
    public boolean isAlreadyCurrent() { return alreadyCurrent; }
    public long getGuildCount() { return guildCount; }
    public long getMemberCount() { return memberCount; }
    public long getPermissionCount() { return permissionCount; }
    /** Legacy permission rows retained in the archive without an equivalent active v4 rule. */
    public long getLegacyOnlyPermissionCount() { return legacyOnlyPermissionCount; }
    public long getBankCount() { return bankCount; }
    public long getPlayerSettingsCount() { return playerSettingsCount; }
    public Path getBackupPath() { return backupPath; }
    public String getBackupSha256() { return backupSha256; }
}

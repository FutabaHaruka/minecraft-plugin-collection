package com.guild.bukkit.startup;

import com.guild.bukkit.service.GuildBuffService;
import com.guild.persistence.StorageConfig;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;

/** The background preparation result. Its directory lease outlives the JDBC repository. */
public final class PreparedStartup implements AutoCloseable {
    private final FileChannel lease;
    private final StartupConfig config;
    private final YamlConfiguration messages;
    private final Path buffFile;
    private final GuildBuffService.Snapshot buffs;

    PreparedStartup(FileChannel lease, StartupConfig config, YamlConfiguration messages,
                    Path buffFile, GuildBuffService.Snapshot buffs) {
        this.lease = lease;
        this.config = config;
        this.messages = messages;
        this.buffFile = buffFile;
        this.buffs = buffs;
    }

    public StorageConfig getStorage() { return config.storage; }
    /** Isolated server target for snapshot restore, or null when {@code storage.restore-target} is absent. */
    public StorageConfig getRestoreTarget() { return config.restoreTarget; }
    public boolean isAutoMigrate() { return config.autoMigrate; }
    public Path getBackupDirectory() { return config.backupDirectory; }
    public YamlConfiguration getConfig() { return config.yaml; }
    public YamlConfiguration getMessages() { return messages; }
    public Path getBuffFile() { return buffFile; }
    public GuildBuffService.Snapshot getBuffs() { return buffs; }

    @Override
    public void close() throws IOException {
        lease.close();
    }
}

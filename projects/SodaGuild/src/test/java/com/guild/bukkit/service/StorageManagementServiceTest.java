package com.guild.bukkit.service;

import com.guild.persistence.StorageConfig;
import org.junit.Test;

import java.nio.file.Paths;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Destination identity checks must ignore driver family for remote databases. */
public final class StorageManagementServiceTest {
    @Test
    public void treatsSameRemoteEndpointAsTheSameStorageAcrossDrivers() {
        StorageConfig mysql = StorageConfig.mysql("127.0.0.1", 3306, "sodaguild_smoke", "u", "p");
        StorageConfig mariadb = StorageConfig.mariadb("127.0.0.1", 3306, "sodaguild_smoke", "other", "other");
        StorageConfig postgres = StorageConfig.postgresql("127.0.0.1", 3306, "sodaguild_smoke", "pg", "pg");
        StorageConfig differentPort = StorageConfig.mariadb("127.0.0.1", 3307, "sodaguild_smoke", "u", "p");
        StorageConfig differentDatabase = StorageConfig.mariadb("127.0.0.1", 3306, "other_db", "u", "p");

        assertTrue(StorageManagementService.sameStorage(mysql, mariadb));
        assertTrue(StorageManagementService.sameStorage(mysql, postgres));
        assertFalse(StorageManagementService.sameStorage(mysql, differentPort));
        assertFalse(StorageManagementService.sameStorage(mysql, differentDatabase));
    }

    @Test
    public void comparesSQLiteByNormalizedPath() {
        StorageConfig left = StorageConfig.sqlite(Paths.get("target", "restore.db"));
        StorageConfig right = StorageConfig.sqlite(Paths.get("target", ".", "restore.db"));
        assertTrue(StorageManagementService.sameStorage(left, right));
    }
}

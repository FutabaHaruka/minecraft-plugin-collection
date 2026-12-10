package com.guild.bukkit.startup;

import com.guild.persistence.StorageConfig;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class StartupConfigStorageTest {
    @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void mariadbUsesItsOwnSectionAndDefaultPort() throws Exception {
        StartupConfig config = parse("storage:\n  type: mariadb\n  mariadb:\n"
                + "    host: db.internal\n    database: guild\n    username: guilduser\n    password: secret\n");
        assertEquals(StorageConfig.Type.MARIADB, config.storage.getType());
        assertEquals(3306, config.storage.getPort());
        assertEquals("db.internal", config.storage.getHost());
        assertEquals(8, config.storage.getMaximumPoolSize());
        assertFalse(config.storage.isAllowNewDatabase());
        assertNull(config.database);
    }

    @Test
    public void postgresqlUsesPortFiveFourThreeTwoAndAcceptsExplicitEmptyDatabaseOptIn() throws Exception {
        StartupConfig config = parse("storage:\n  type: postgresql\n  initialize-empty-database: true\n"
                + "  postgresql:\n    host: localhost\n    database: guild\n    username: postgres\n"
                + "    password: ''\n    pool-size: 4\n");
        assertEquals(StorageConfig.Type.POSTGRESQL, config.storage.getType());
        assertEquals(5432, config.storage.getPort());
        assertEquals(4, config.storage.getMaximumPoolSize());
        assertTrue(config.storage.isAllowNewDatabase());
        assertNull(config.database);
    }

    @Test
    public void mysqlSectionStillParsesWithoutTheNewSections() throws Exception {
        StartupConfig config = parse("storage:\n  type: mysql\n  mysql:\n"
                + "    host: localhost\n    port: 3307\n    database: guild\n    username: root\n    password: ''\n");
        assertEquals(StorageConfig.Type.MYSQL, config.storage.getType());
        assertEquals(3307, config.storage.getPort());
        assertFalse(config.storage.isAllowNewDatabase());
    }

    @Test
    public void sqliteKeepsTheLocalFileLayout() throws Exception {
        StartupConfig config = parse("storage:\n  type: sqlite\n  sqlite-file: data/guilds.db\n");
        assertEquals(StorageConfig.Type.SQLITE, config.storage.getType());
        assertNotNull(config.database);
        assertEquals(config.database, config.storage.getSqlitePath());
        assertTrue(config.storage.isAllowNewDatabase());
    }

    @Test
    public void unsupportedTypeAndMissingSectionsAreRejected() throws Exception {
        List<String> warnings = new ArrayList<String>();
        try {
            parse("storage:\n  type: postgres\n", warnings);
            fail("Expected an unsupported storage type to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("storage.type"));
        }
        try {
            parse("storage:\n  type: postgresql\n  postgresql:\n    host: localhost\n", warnings);
            fail("Expected a missing database name to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("storage.postgresql.database"));
        }
    }

    @Test
    public void everyConfiguredTargetIsDescribedWithoutCredentials() throws Exception {
        StartupConfig config = parse("storage:\n  type: mariadb\n  mariadb:\n"
                + "    host: db.internal\n    database: guild\n    username: guilduser\n    password: topsecret\n");
        String description = config.storage.describe();
        assertTrue(description, description.contains("mariadb://db.internal:3306/guild"));
        assertFalse(description, description.contains("topsecret"));
        assertFalse(description, description.contains("guilduser"));
    }

    @Test
    public void restoreTargetIsOptional() throws Exception {
        StartupConfig config = parse("storage:\n  type: sqlite\n  sqlite-file: guilds.db\n");
        assertNull(config.restoreTarget);
    }

    @Test
    public void restoreTargetUsesTheSameFieldLayoutAsTheActiveSection() throws Exception {
        StartupConfig config = parse("storage:\n  type: sqlite\n  sqlite-file: guilds.db\n"
                + "  restore-target:\n    type: postgresql\n    host: 10.0.0.9\n    database: guild_restore\n"
                + "    username: restorer\n    password: ''\n");
        assertNotNull(config.restoreTarget);
        assertEquals(StorageConfig.Type.POSTGRESQL, config.restoreTarget.getType());
        assertEquals(5432, config.restoreTarget.getPort());
        assertEquals(4, config.restoreTarget.getMaximumPoolSize());
        assertTrue(config.restoreTarget.isAllowNewDatabase());
        assertFalse(config.restoreTarget.describe().contains("restorer"));
    }

    @Test
    public void restoreTargetCannotPointAtTheActiveDatabase() throws Exception {
        try {
            parse("storage:\n  type: mariadb\n  mariadb:\n    host: db.internal\n    database: guild\n"
                    + "    username: guilduser\n    password: ''\n"
                    + "  restore-target:\n    type: mariadb\n    host: db.internal\n    database: guild\n"
                    + "    username: guilduser\n    password: ''\n");
            fail("Expected a restore target matching the active database to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("storage.restore-target"));
        }
    }

    @Test
    public void restoreTargetRejectsSqliteAndMissingFields() throws Exception {
        try {
            parse("storage:\n  type: sqlite\n  sqlite-file: guilds.db\n"
                    + "  restore-target:\n    type: sqlite\n    sqlite-file: other.db\n");
            fail("Expected a local restore target to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("storage.restore-target.type"));
        }
        try {
            parse("storage:\n  type: sqlite\n  sqlite-file: guilds.db\n"
                    + "  restore-target:\n    type: postgresql\n    host: 10.0.0.9\n");
            fail("Expected a missing restore-target database to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("storage.restore-target.database"));
        }
    }

    private StartupConfig parse(String storageSection) throws Exception {
        return parse(storageSection, new ArrayList<String>());
    }

    private StartupConfig parse(String storageSection, List<String> warnings) throws Exception {
        Path directory = temporaryFolder.newFolder().toPath();
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("config-version: 4\n" + storageSection);
        return new StartupConfig(yaml, new YamlConfiguration(), directory, warnings::add);
    }
}

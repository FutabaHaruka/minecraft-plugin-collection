package com.guild.bukkit.startup;

import com.guild.persistence.StorageConfig;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class StartupFilesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final List<String> warnings = new ArrayList<>();
    private Path oldDirectory;
    private Path target;

    @Before
    public void setUp() {
        Path plugins = temporary.getRoot().toPath();
        oldDirectory = plugins.resolve("Guild");
        target = plugins.resolve("SodaGuild");
    }

    @Test
    public void freshStartupCreatesARealDatabaseAndReusesIt() throws Exception {
        Path database = target.resolve("guilds.db");
        try (PreparedStartup first = prepare()) {
            assertEquals(database, first.getStorage().getSqlitePath());
            assertEquals(4, first.getConfig().getInt("config-version"));
            assertTrue(Files.size(database) > 0L);
            assertTrue(Files.isRegularFile(first.getBuffFile()));
            assertNotNull(first.getBuffs());
            sql(database, "CREATE TABLE guilds(guild_id INTEGER PRIMARY KEY)", "INSERT INTO guilds VALUES(419)");
            assertTrue(assertThrows(IOException.class, this::prepare).getMessage().contains("正在关闭的实例"));
        }
        byte[] original = Files.readAllBytes(database);
        try (PreparedStartup second = prepare()) {
            assertEquals(database, second.getStorage().getSqlitePath());
            assertEquals("419", single(database, "SELECT guild_id FROM guilds"));
        }
        assertArrayEquals(original, Files.readAllBytes(database));
        assertFalse(Files.exists(target.resolve(StartupFiles.PENDING)));
        assertFalse(Files.exists(target.resolve(StartupFiles.COMPLETE)));
    }

    @Test
    public void v3UsesTheRealHistoricalPathAndNeverRewritesTheOriginal() throws Exception {
        Path oldConfig = oldDirectory.resolve("config.yml");
        write(oldConfig, "# preserve this comment\nconfig-version: 1.1\nlanguage: en_us\n"
                + "database:\n  type: sqlite\n  sqlite-file: guild.db\n  password: do-not-log-this\n");
        Path legacyLanguage = oldDirectory.resolve("lang/en_US.yml");
        write(legacyLanguage, "test.imported: Old text: with a colon\n");
        write(oldDirectory.resolve("buff.yml"), "enabled: false\nlevels: {}\n");
        write(oldDirectory.resolve("guild.db"), "misleading path in the original config comment");
        write(oldDirectory.resolve("private.yml"), "do not copy");
        Path source = oldDirectory.resolve("guilds.db");
        sql(source, "CREATE TABLE guilds(name TEXT PRIMARY KEY)", "INSERT INTO guilds VALUES('Original')");
        byte[] original = Files.readAllBytes(source);
        byte[] originalConfig = Files.readAllBytes(oldConfig);
        Path destination = target.resolve("guilds.db");

        try (PreparedStartup first = prepare()) {
            assertEquals(destination, first.getStorage().getSqlitePath());
            assertEquals("Old text: with a colon", first.getMessages().getString("test.imported"));
            assertArrayEquals(originalConfig, Files.readAllBytes(target.resolve("config.yml")));
            assertArrayEquals(Files.readAllBytes(legacyLanguage), Files.readAllBytes(target.resolve("lang/en_US.yml")));
            assertArrayEquals(Files.readAllBytes(oldDirectory.resolve("buff.yml")), Files.readAllBytes(first.getBuffFile()));
            assertEquals("Original", single(destination, "SELECT name FROM guilds"));
            sql(destination, "UPDATE guilds SET name = 'New' ");
        }
        try (PreparedStartup second = prepare()) {
            assertEquals(destination, second.getStorage().getSqlitePath());
            assertEquals("New", single(destination, "SELECT name FROM guilds"));
        }
        assertTrue(warnings.stream().anyMatch(warning -> warning.contains("database.sqlite-file")));
        assertTrue(warnings.stream().noneMatch(warning -> warning.contains("do-not-log-this")));
        assertArrayEquals(original, Files.readAllBytes(source));
        assertArrayEquals(originalConfig, Files.readAllBytes(oldConfig));
        assertFalse(Files.exists(target.resolve("private.yml")));
        assertFalse(Files.exists(target.resolve("guild.db")));
        assertFalse(Files.exists(target.resolve(StartupFiles.PENDING)));
        assertTrue(Files.isRegularFile(target.resolve(StartupFiles.COMPLETE)));
    }

    @Test
    public void v4ReusesTheConfiguredPathAndKeepsGuildIds() throws Exception {
        String relative = "data folder/公会.sqlite";
        write(oldDirectory.resolve("config.yml"), v4(relative));
        Path source = oldDirectory.resolve(relative);
        sql(source, "CREATE TABLE guilds(guild_id INTEGER PRIMARY KEY, name TEXT)",
                "INSERT INTO guilds VALUES(701, 'Legacy V4')");
        byte[] original = Files.readAllBytes(source);
        Path destination = target.resolve(relative);
        for (int attempt = 0; attempt < 2; attempt++) {
            try (PreparedStartup prepared = prepare()) {
                assertEquals(destination, prepared.getStorage().getSqlitePath());
                assertEquals("701", single(destination, "SELECT guild_id FROM guilds"));
                assertArrayEquals(original, Files.readAllBytes(destination));
            }
        }
        assertArrayEquals(original, Files.readAllBytes(source));
        write(target.resolve("config.yml"), v4("different.db"));
        assertTrue(assertThrows(IOException.class, this::prepare).getMessage().contains("与已导入记录不一致"));
        assertFalse(Files.exists(target.resolve("different.db")));
    }

    @Test
    public void twoConfiguredDirectoriesKeepTheirIndependentDatabases() throws Exception {
        write(oldDirectory.resolve("config.yml"), v4("guilds.db"));
        Path oldDatabase = oldDirectory.resolve("guilds.db");
        sql(oldDatabase, "CREATE TABLE guilds(guild_id INTEGER PRIMARY KEY)", "INSERT INTO guilds VALUES(10)");
        Path database = target.resolve("guilds.db");
        sql(database, "CREATE TABLE guilds(guild_id INTEGER PRIMARY KEY)", "INSERT INTO guilds VALUES(20)");
        write(target.resolve("config.yml"), "config-version: 4\nstorage:\n  type: sqlite\n");
        byte[] destinationConfig = Files.readAllBytes(target.resolve("config.yml"));
        try (PreparedStartup prepared = prepare()) {
            assertEquals(database, prepared.getStorage().getSqlitePath());
            assertEquals("20", single(database, "SELECT guild_id FROM guilds"));
        }
        assertEquals("10", single(oldDatabase, "SELECT guild_id FROM guilds"));
        assertArrayEquals(destinationConfig, Files.readAllBytes(target.resolve("config.yml")));
        assertFalse(Files.exists(target.resolve(StartupFiles.COMPLETE)));
    }

    @Test
    public void explicitDestinationCannotShareTheLegacyDatabaseThroughAHardLink() throws Exception {
        Path source = oldDirectory.resolve("guilds.db");
        write(oldDirectory.resolve("config.yml"), "config-version: 1.1\n");
        sql(source, "CREATE TABLE guilds(name TEXT PRIMARY KEY)", "INSERT INTO guilds VALUES('Original')");
        write(target.resolve("config.yml"), v4("guilds.db"));
        try {
            Files.createLink(target.resolve("guilds.db"), source);
        } catch (IOException | UnsupportedOperationException unavailable) {
            Assume.assumeNoException(unavailable);
        }
        assertTrue(assertThrows(IOException.class, this::prepare).getMessage().contains("共用同一个文件"));
        assertEquals("Original", single(source, "SELECT name FROM guilds"));
    }

    @Test
    public void twoDirectoriesWithAnImplicitOrMissingDestinationRefuseToStart() throws Exception {
        write(oldDirectory.resolve("config.yml"), "config-version: 1.1\n");
        sql(oldDirectory.resolve("guilds.db"), "CREATE TABLE guilds(name TEXT PRIMARY KEY)");
        write(target.resolve("config.yml"), "config-version: 4\n");
        assertTrue(assertThrows(IOException.class, this::prepare).getMessage().contains("storage.type"));
        write(target.resolve("config.yml"), v4("wrong.db"));
        assertTrue(assertThrows(IOException.class, this::prepare).getMessage().contains("wrong.db"));
        assertFalse(Files.exists(target.resolve("wrong.db")));
    }

    @Test
    public void existingArtifactsBlockAccidentalEmptyDatabaseCreation() throws Exception {
        write(target.resolve("config.yml"), v4("data/new.db"));
        write(target.resolve("backups/guilds.db.v3-backup"), "possible recovery asset");
        assertTrue(assertThrows(IOException.class, this::prepare).getMessage().contains("候选恢复文件"));
        assertFalse(Files.exists(target.resolve("data/new.db")));
        Files.delete(target.resolve("backups/guilds.db.v3-backup"));
        try (PreparedStartup prepared = prepare()) {
            assertEquals(target.resolve("data/new.db"), prepared.getStorage().getSqlitePath());
            assertTrue(Files.size(prepared.getStorage().getSqlitePath()) > 0L);
        }
    }

    @Test
    public void pendingImportStopsRelaunchBeforeAnyConfigOrDatabaseCanBeCreated() throws Exception {
        Path staged = target.resolve(StartupFiles.PENDING).resolve("guilds.db");
        write(staged, "incomplete file");
        byte[] original = Files.readAllBytes(staged);
        assertTrue(assertThrows(IOException.class, this::prepare).getMessage().contains(StartupFiles.PENDING));
        assertArrayEquals(original, Files.readAllBytes(staged));
        assertFalse(Files.exists(target.resolve("config.yml")));
        assertFalse(Files.exists(target.resolve("guilds.db")));
    }

    @Test
    public void nonemptyWalOrRollbackJournalNeverEntersTheSnapshot() throws Exception {
        Path source = oldDirectory.resolve("guilds.db");
        write(oldDirectory.resolve("config.yml"), "config-version: 1.1\n");
        sql(source, "CREATE TABLE guilds(name TEXT PRIMARY KEY)", "INSERT INTO guilds VALUES('Original')");
        byte[] original = Files.readAllBytes(source);
        for (String suffix : new String[] {"-wal", "-journal"}) {
            Path sidecar = oldDirectory.resolve("guilds.db" + suffix);
            write(sidecar, "unresolved");
            IOException failure = assertThrows(IOException.class, this::prepare);
            assertTrue(failure.getMessage().contains(sidecar.toString()));
            assertTrue(failure.getMessage().contains("10 字节"));
            assertEquals("unresolved", new String(Files.readAllBytes(sidecar), StandardCharsets.UTF_8));
            assertArrayEquals(original, Files.readAllBytes(source));
            assertFalse(Files.exists(target.resolve("config.yml")));
            assertFalse(Files.exists(target.resolve("guilds.db")));
            Files.delete(sidecar);
        }
    }

    @Test
    public void invalidSourceLeavesARecoverablePendingSnapshotAndOriginalIntact() throws Exception {
        Path source = oldDirectory.resolve("guilds.db");
        write(source, "broken database");
        write(oldDirectory.resolve("config.yml"), "config-version: 1.1\n");
        byte[] original = Files.readAllBytes(source);
        IOException failure = assertThrows(IOException.class, this::prepare);
        assertTrue(failure.getMessage().contains(StartupFiles.PENDING));
        assertArrayEquals(original, Files.readAllBytes(source));
        assertArrayEquals(original, Files.readAllBytes(target.resolve(StartupFiles.PENDING).resolve("guilds.db")));
        assertFalse(Files.exists(target.resolve("guilds.db")));
        assertFalse(Files.exists(target.resolve(StartupFiles.COMPLETE)));
    }

    @Test
    public void unsafeDestinationPathAndUnknownTypeFailBeforeCreatingAFile() throws Exception {
        write(target.resolve("config.yml"), v4("../escape.db"));
        assertTrue(assertThrows(IllegalArgumentException.class, this::prepare).getMessage().contains("storage.sqlite-file"));
        assertFalse(Files.exists(target.resolveSibling("escape.db")));
        write(target.resolve("config.yml"), "config-version: 4\nstorage:\n  type: postgres\n");
        assertTrue(assertThrows(IllegalArgumentException.class, this::prepare).getMessage().contains("storage.type"));
        write(target.resolve("config.yml"), "config-version: 7\n");
        assertTrue(assertThrows(IllegalArgumentException.class, this::prepare).getMessage().contains("config-version"));
    }

    @Test
    public void sqliteLinkToOutsideTheDataDirectoryIsRejected() throws Exception {
        write(target.resolve("config.yml"), v4("guilds.db"));
        Path outside = target.resolveSibling("outside.db");
        sql(outside, "CREATE TABLE guilds(guild_id INTEGER PRIMARY KEY)", "INSERT INTO guilds VALUES(21)");
        try {
            Files.createSymbolicLink(target.resolve("guilds.db"), outside);
        } catch (IOException | UnsupportedOperationException unavailable) {
            Assume.assumeNoException(unavailable);
        }
        assertTrue(assertThrows(IOException.class, this::prepare).getMessage().contains("拒绝链接"));
        assertEquals("21", single(outside, "SELECT guild_id FROM guilds"));
    }

    @Test
    public void mysqlRequiresExplicitConnectionFieldsAndDoesNotOpenAConnectionDuringPreparation() throws Exception {
        write(target.resolve("config.yml"), "config-version: 4\nstorage:\n  type: mysql\n  mysql:\n"
                + "    host: localhost\n    port: 3307\n    database: guild\n    username: guilduser\n    password: ''\n");
        try (PreparedStartup prepared = prepare()) {
            assertEquals(StorageConfig.Type.MYSQL, prepared.getStorage().getType());
            assertEquals(3307, prepared.getStorage().getPort());
        }
        assertFalse(Files.exists(target.resolve("guilds.db")));
        write(target.resolve("config.yml"), "config-version: 4\nstorage:\n  type: mysql\n  mysql:\n    host: localhost\n");
        assertTrue(assertThrows(IllegalArgumentException.class, this::prepare).getMessage().contains("storage.mysql.database"));
    }

    private PreparedStartup prepare() throws IOException {
        return StartupFiles.prepare(target, name -> getClass().getResourceAsStream("/" + name), warnings::add);
    }

    private static String v4(String sqliteFile) {
        return "config-version: 4\nstorage:\n  type: sqlite\n  sqlite-file: '" + sqliteFile + "'\n";
    }

    private static void write(Path path, String text) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void sql(Path path, String... commands) throws Exception {
        Files.createDirectories(path.getParent());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path); Statement statement = connection.createStatement()) {
            for (String command : commands) statement.execute(command);
        }
    }

    private static String single(Path path, String query) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(query)) {
            assertTrue(result.next());
            return result.getString(1);
        }
    }
}

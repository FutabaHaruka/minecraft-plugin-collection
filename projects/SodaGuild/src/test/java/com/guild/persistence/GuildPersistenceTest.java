package com.guild.persistence;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildMember;
import com.guild.core.GuildName;
import com.guild.core.GuildPermissionKey;
import com.guild.core.GuildRole;
import com.guild.bukkit.service.JdbcGuildRepositoryAdapter;
import com.guild.bukkit.service.PlayerSettingsService;
import com.zaxxer.hikari.HikariDataSource;
import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class GuildPersistenceTest {
    @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void createAndRepeatedRenameKeepsIdMembersAndBank() throws Exception {
        Opened opened = open("rename.db");
        try {
            GuildRepository repository = new GuildRepository(opened.dataSource);
            UUID owner = UUID.randomUUID();
            UUID member = UUID.randomUUID();
            Guild guild = new Guild(new GuildId(0L), new GuildName("&aAlpha"), owner);
            guild.addMember(member);
            guild.deposit(75L);
            GuildId id = repository.create(guild);

            repository.rename(id, new GuildName("&bBravo"));
            repository.rename(id, new GuildName("&cCharlie"));
            Guild restored = repository.findById(id).get();
            assertEquals(id, restored.getGuildId());
            assertTrue(restored.hasMember(member));
            assertEquals(75L, restored.getBankBalance());
            assertEquals("Charlie", restored.getName().getPlain());
            assertEquals(id, repository.findByPlayerId(member).get().getGuildId());
        } finally { opened.close(); }
    }

    @Test
    public void colorNamesCollideOnPlainNormalizedName() throws Exception {
        Opened opened = open("names.db");
        try {
            GuildRepository repository = new GuildRepository(opened.dataSource);
            repository.create(new Guild(new GuildId(0L), new GuildName("&aAlpha"), UUID.randomUUID()));
            try {
                repository.create(new Guild(new GuildId(0L), new GuildName("&b alpha "), UUID.randomUUID()));
                fail("Expected normalized color-free collision");
            } catch (DuplicateGuildNameException expected) {
                assertTrue(expected.getMessage().contains("alpha"));
            }
        } finally { opened.close(); }
    }

    @Test
    public void playerMayBelongToOnlyOneGuild() throws Exception {
        Opened opened = open("membership.db");
        try {
            GuildRepository repository = new GuildRepository(opened.dataSource);
            UUID owner = UUID.randomUUID();
            repository.create(new Guild(new GuildId(0L), new GuildName("One"), owner));
            try {
                repository.create(new Guild(new GuildId(0L), new GuildName("Two"), owner));
                fail("Expected global member uniqueness failure");
            } catch (PersistenceException expected) {
                assertTrue(expected.getMessage().contains("already belongs"));
            }
        } finally { opened.close(); }
    }

    @Test
    public void bankApplyCommitsBalanceAndAppendOnlyLedgerTogether() throws Exception {
        Opened opened = open("bank-ledger.db");
        try {
            GuildRepository repository = new GuildRepository(opened.dataSource);
            GuildId id = repository.create(new Guild(new GuildId(0L), new GuildName("Bank"), UUID.randomUUID()));
            GuildBankRepository bank = new GuildBankRepository(opened.dataSource);
            UUID actor = UUID.randomUUID();
            Guild staleSnapshot = repository.findById(id).get();

            assertEquals(25L, bank.apply(id, 25L, actor, "player_deposit"));
            assertEquals(15L, bank.apply(id, -10L, actor, "player_withdraw"));
            try {
                bank.apply(id, Long.MIN_VALUE, actor, "rejected_withdraw");
                fail("Expected invalid balance");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("invalid"));
            }
            repository.save(staleSnapshot);
            assertEquals(15L, repository.findById(id).get().getBankBalance());

            List<BankLedgerEntry> ledger = bank.listLedger(id, 10);
            assertEquals(2, ledger.size());
            assertEquals(-10L, ledger.get(0).getAmount());
            assertEquals(15L, ledger.get(0).getBalanceAfter());
            assertEquals("player_withdraw", ledger.get(0).getReason());
            assertEquals(25L, ledger.get(1).getAmount());
            assertEquals(actor, ledger.get(1).getActorId());
        } finally { opened.close(); }
    }

    @Test
    public void commitWithoutAcknowledgmentIsDistinguishedFromRollback() throws Exception {
        Opened opened = open("commit-uncertain.db");
        try {
            GuildRepository repository = new GuildRepository(opened.dataSource);
            GuildId id = repository.create(new Guild(new GuildId(0L), new GuildName("Commit"), UUID.randomUUID()));
            DataSource uncertain = proxy(DataSource.class, (ignored, method, args) -> {
                Connection connection = opened.dataSource.getConnection();
                return proxy(Connection.class, (wrapped, operation, parameters) -> {
                    Object result = invoke(connection, operation, parameters);
                    if ("commit".equals(operation.getName())) { throw new SQLException("simulated lost commit acknowledgment"); }
                    return result;
                });
            });

            try {
                new GuildBankRepository(uncertain).apply(id, 13L, null, "deposit");
                fail("Expected a distinct uncertainty exception");
            } catch (PersistenceException.CommitUncertainException expected) {
                assertEquals("simulated lost commit acknowledgment", expected.getCause().getMessage());
            }
            assertEquals(13L, repository.findById(id).get().getBankBalance());
            assertEquals(1, new GuildBankRepository(opened.dataSource).listLedger(id, 10).size());
        } finally { opened.close(); }
    }

    @Test
    public void experienceBatchUpdatesGuildAndMemberDailyTotalsTogether() throws Exception {
        Opened opened = open("experience.db");
        try {
            GuildRepository repository = new GuildRepository(opened.dataSource);
            UUID owner = UUID.randomUUID();
            UUID member = UUID.randomUUID();
            Guild source = new Guild(new GuildId(0L), new GuildName("Experience"), owner);
            source.addMember(member);
            GuildId id = repository.create(source);
            Map<UUID, Long> contributions = new LinkedHashMap<UUID, Long>();
            contributions.put(owner, Long.valueOf(4L));
            contributions.put(member, Long.valueOf(6L));

            Guild committed = repository.addExperience(id, contributions);
            assertEquals(10L, committed.getExperience());
            assertEquals(10L, committed.getDailyExperience());
            assertEquals(4L, committed.getMember(owner).getContribution());
            assertEquals(4L, committed.getMember(owner).getDailyContribution());
            assertEquals(6L, committed.getMember(member).getContribution());
            assertEquals(6L, committed.getMember(member).getDailyContribution());

            Guild reloaded = repository.findById(id).get();
            assertEquals(10L, reloaded.getExperience());
            assertEquals(6L, reloaded.getMember(member).getDailyContribution());
        } finally { opened.close(); }
    }

    @Test
    public void jdbcAdapterWritesConsistentBackupToConfiguredDirectory() throws Exception {
        Opened opened = openWithoutSchema("configured-backup.db");
        try {
            UUID owner = UUID.randomUUID();
            createLegacySchema(opened.dataSource);
            insertLegacyGuild(opened.dataSource, "Backup", owner, "OWNER");
            Path backupDirectory = temporaryFolder.getRoot().toPath().resolve("configured-backups' directory");
            JdbcGuildRepositoryAdapter adapter = new JdbcGuildRepositoryAdapter(opened.config, true, backupDirectory);
            try {
                adapter.open();
                MigrationReport report = adapter.getMigrationReport();
                assertNotNull(report.getBackupPath());
                assertEquals(backupDirectory.toAbsolutePath().normalize(), report.getBackupPath().getParent());
                assertTrue(report.getBackupPath().toFile().isFile());
                try (HikariDataSource backup = DataSourceFactory.create(StorageConfig.sqlite(report.getBackupPath()))) {
                    assertTrue(tableHasColumn(backup, "guilds", "name"));
                    assertFalse(tableExists(backup, "guilds_v3_legacy"));
                    assertEquals(1L, count(backup, "guild_members"));
                }
            } finally { adapter.close(); }
        } finally { opened.close(); }
    }

    @Test
    public void migratesLegacyV3AndKeepsOriginalTables() throws Exception {
        Opened opened = openWithoutSchema("legacy-ok.db");
        try {
            UUID owner = UUID.randomUUID();
            createLegacySchema(opened.dataSource);
            insertLegacyGuild(opened.dataSource, "&aLegacy", owner, "OWNER");
            MigrationReport report = new MigrationService(opened.dataSource, opened.config,
                    Clock.fixed(Instant.ofEpochMilli(123456789L), ZoneOffset.UTC)).migrate();
            assertTrue(report.isApplied());
            assertNotNull(report.getBackupPath());
            assertTrue(report.getBackupPath().toFile().isFile());
            assertEquals(64, report.getBackupSha256().length());
            GuildRepository repository = new GuildRepository(opened.dataSource);
            Optional<Guild> migrated = repository.findByName(new GuildName("Legacy"));
            assertTrue(migrated.isPresent());
            assertEquals(owner, migrated.get().getOwnerId());
            assertTrue(migrated.get().hasMember(owner));
            assertTrue(tableHasColumn(opened.dataSource, "guilds_v3_legacy", "name"));
            assertTrue(tableHasColumn(opened.dataSource, "guilds", "guild_id"));
            assertTrue(new DatabaseDiagnostics(opened.dataSource).inspect().isHealthy());
        } finally { opened.close(); }
    }

    @Test
    public void migrationPreservesMutesIndependentPermissionsAndDataAcrossReopen() throws Exception {
        Opened opened = openWithoutSchema("legacy-data.db");
        UUID owner = UUID.randomUUID();
        UUID officer = UUID.randomUUID();
        UUID expired = UUID.randomUUID();
        UUID cleared = UUID.randomUUID();
        UUID defaultOwner = UUID.randomUUID();
        Clock clock = Clock.fixed(Instant.ofEpochMilli(123456L), ZoneOffset.UTC);
        try {
            createLegacySchema(opened.dataSource);
            insertLegacyGuild(opened.dataSource, "Custom", owner, "OWNER");
            insertLegacyGuild(opened.dataSource, "Defaults", defaultOwner, "OWNER");
            executeSql(opened.dataSource, "UPDATE guild_members SET muted=1 WHERE guild_name='Custom'",
                    "INSERT INTO guild_permissions VALUES ('Custom','invite',1),('Custom','kick',3),('Custom','withdraw',2)",
                    "INSERT INTO guild_banks VALUES ('Custom',42)", "INSERT INTO player_settings VALUES ('" + officer + "',0,1)");
            insertLegacyMember(opened.dataSource, "Custom", officer, "OFFICER", true, 234567L);
            insertLegacyMember(opened.dataSource, "Custom", expired, "MEMBER", true, 34567L);
            insertLegacyMember(opened.dataSource, "Custom", cleared, "MEMBER", false, 234567L);

            MigrationReport report = new MigrationService(opened.dataSource, opened.config, clock).migrate();
            assertEquals(2L, report.getGuildCount());
            assertEquals(5L, report.getMemberCount());
            assertEquals(4L, report.getPermissionCount());
            assertEquals(1L, report.getLegacyOnlyPermissionCount());
            assertEquals(1L, report.getBankCount());
            assertEquals(1L, report.getPlayerSettingsCount());
            assertEquals(3L, count(opened.dataSource, "guild_permissions_v3_legacy"));
            assertEquals(2L, count(opened.dataSource, "guild_migration_map"));
            GuildRepository repository = new GuildRepository(opened.dataSource);
            Guild guild = repository.findByName(new GuildName("Custom")).get();
            assertEquals(GuildMember.INDEFINITE_MUTE, guild.getMember(owner).getMutedUntilEpochMillis());
            assertEquals(234567L, guild.getMember(officer).getMutedUntilEpochMillis());
            assertTrue(guild.getMember(officer).isMutedAt(clock.millis()));
            assertFalse(guild.getMember(officer).isMutedAt(234567L));
            assertFalse(guild.getMember(expired).isMutedAt(clock.millis()));
            assertEquals(0L, guild.getMember(cleared).getMutedUntilEpochMillis());
            assertEquals(GuildRole.ADMIN, guild.getMember(officer).getRole());
            assertEquals(GuildRole.MEMBER, guild.getPermissionMinimumRole(GuildPermissionKey.INVITE));
            assertEquals(GuildRole.OWNER, guild.getPermissionMinimumRole(GuildPermissionKey.KICK));
            assertEquals(GuildPermissionKey.MEMBER_MANAGE.getDefaultMinimumRole(), guild.getPermissionMinimumRole(GuildPermissionKey.MEMBER_MANAGE));
            assertEquals(42L, guild.getBankBalance());
            Guild defaults = repository.findByName(new GuildName("Defaults")).get();
            assertEquals(GuildRole.OWNER, defaults.getPermissionMinimumRole(GuildPermissionKey.INVITE));
            assertEquals(GuildRole.ADMIN, defaults.getPermissionMinimumRole(GuildPermissionKey.KICK));

            executeSql(opened.dataSource, "UPDATE guild_members SET muted_until=0 WHERE player_uuid='" + owner + "'",
                    "UPDATE guild_permissions SET minimum_role='DEPUTY' WHERE guild_id=" + guild.getId().value() + " AND permission_key='INVITE'");
            opened.close();
            try (HikariDataSource reopened = DataSourceFactory.create(opened.config)) {
                MigrationReport reopening = new MigrationService(reopened, opened.config, clock).migrate();
                assertTrue(reopening.isAlreadyCurrent());
                assertNull(reopening.getBackupPath());
                Guild saved = new GuildRepository(reopened).findById(guild.getId()).get();
                assertEquals(0L, saved.getMember(owner).getMutedUntilEpochMillis());
                assertEquals(GuildRole.DEPUTY, saved.getPermissionMinimumRole(GuildPermissionKey.INVITE));
                assertEquals(GuildRole.OWNER, saved.getPermissionMinimumRole(GuildPermissionKey.KICK));
                assertEquals(1L, count(reopened, "guild_schema_history"));
            }
        } finally { opened.close(); }
    }

    @Test
    public void existingV4UsesConfiguredMemberManageWhenIndependentRulesAreAbsent() throws Exception {
        Opened opened = open("existing-v4.db");
        try {
            GuildRepository repository = new GuildRepository(opened.dataSource);
            Guild guild = new Guild(new GuildId(0L), new GuildName("Existing"), UUID.randomUUID());
            guild.setPermissionMinimumRole(GuildPermissionKey.MEMBER_MANAGE, GuildRole.OWNER);
            GuildId id = repository.create(guild);
            assertTrue(new MigrationService(opened.dataSource, opened.config, Clock.systemUTC()).migrate().isAlreadyCurrent());
            Guild saved = repository.findById(id).get();
            assertEquals(GuildRole.OWNER, saved.getPermissionMinimumRole(GuildPermissionKey.INVITE));
            assertEquals(GuildRole.OWNER, saved.getPermissionMinimumRole(GuildPermissionKey.KICK));
            saved.setPermissionMinimumRole(GuildPermissionKey.MEMBER_MANAGE, GuildRole.MEMBER);
            repository.save(saved);
            Guild reloaded = repository.findById(id).get();
            assertEquals(GuildRole.MEMBER, reloaded.getPermissionMinimumRole(GuildPermissionKey.INVITE));
            assertEquals(GuildRole.MEMBER, reloaded.getPermissionMinimumRole(GuildPermissionKey.KICK));
        } finally { opened.close(); }
    }

    @Test
    public void migrationKeepsCoreSafeNamesLongerThanDefaultServerPolicy() throws Exception {
        Opened opened = openWithoutSchema("legacy-core-limit.db");
        try {
            UUID owner = UUID.randomUUID();
            createLegacySchema(opened.dataSource);
            insertLegacyGuild(opened.dataSource, "ABCDEFGHIJKLMNOPQRST", owner, "OWNER");

            new MigrationService(opened.dataSource, opened.config, Clock.systemUTC()).migrate();

            GuildRepository repository = new GuildRepository(opened.dataSource);
            assertTrue(repository.findByName(new GuildName("ABCDEFGHIJKLMNOPQRST")).isPresent());
        } finally { opened.close(); }
    }

    @Test
    public void legacyConflictLeavesV3TablesUntouched() throws Exception {
        Opened opened = openWithoutSchema("legacy-conflict.db");
        try {
            createLegacySchema(opened.dataSource);
            insertLegacyGuild(opened.dataSource, "&aAlpha", UUID.randomUUID(), "OWNER");
            insertLegacyGuild(opened.dataSource, "&b alpha", UUID.randomUUID(), "OWNER");
            try {
                new MigrationService(opened.dataSource, opened.config, Clock.systemUTC()).migrate();
                fail("Expected migration conflict");
            } catch (MigrationConflictException expected) {
                assertTrue(expected.getMessage().contains("normalized guild-name collision"));
            }
            assertLegacyTablesUnchanged(opened.dataSource);
            try (Stream<Path> files = Files.list(temporaryFolder.getRoot().toPath())) {
                assertFalse(files.anyMatch(path -> path.getFileName().toString().contains("v3-backup")));
            }
        } finally { opened.close(); }
    }

    @Test
    public void migrationPreflightReportsOrphansAndCanonicalUuidCollisions() throws Exception {
        Opened opened = openWithoutSchema("preflight.db");
        try {
            UUID owner = UUID.fromString("abc12345-1234-1234-1234-123456789abc");
            createLegacySchema(opened.dataSource);
            insertLegacyGuild(opened.dataSource, "Legacy", owner, "OWNER");
            executeSql(opened.dataSource, "INSERT INTO guild_permissions VALUES ('Missing','invite',2)",
                    "INSERT INTO guild_banks VALUES ('Missing',5)",
                    "INSERT INTO player_settings (uuid) VALUES ('" + owner + "'),('" + owner.toString().toUpperCase(java.util.Locale.ROOT) + "')");

            try {
                new MigrationService(opened.dataSource, opened.config, Clock.systemUTC()).migrate();
                fail("Expected orphan and duplicate reports");
            } catch (MigrationConflictException expected) {
                assertTrue(expected.getMessage().contains("orphan permission invite references Missing"));
                assertTrue(expected.getMessage().contains("orphan bank references Missing"));
                assertTrue(expected.getMessage().contains("duplicate player settings: " + owner));
            }
            assertLegacyTablesUnchanged(opened.dataSource);
            assertEquals(2L, count(opened.dataSource, "player_settings"));
        } finally { opened.close(); }
    }

    @Test
    public void configuredBackupFailureLeavesLegacySchemaInPlace() throws Exception {
        Opened opened = openWithoutSchema("bad-backup.db");
        try {
            createLegacySchema(opened.dataSource);
            insertLegacyGuild(opened.dataSource, "Backup", UUID.randomUUID(), "OWNER");
            Path backupDirectory = temporaryFolder.newFile("existing-file").toPath();
            try (JdbcGuildRepositoryAdapter adapter = new JdbcGuildRepositoryAdapter(opened.config, true, backupDirectory)) {
                try {
                    adapter.open();
                    fail("Expected configured backup creation to fail");
                } catch (PersistenceException expected) {
                    assertTrue(expected.getMessage().contains(backupDirectory.toString()));
                }
            }
            assertLegacyTablesUnchanged(opened.dataSource);
        } finally { opened.close(); }
    }

    @Test
    public void busyWalCheckpointStopsBeforeBackupAndMigration() throws Exception {
        File file = temporaryFolder.newFile("busy-checkpoint.db");
        StorageConfig config = StorageConfig.sqlite(file.toPath()).withBusyTimeoutMillis(100L);
        try (HikariDataSource dataSource = DataSourceFactory.create(config)) {
            createLegacySchema(dataSource);
            insertLegacyGuild(dataSource, "Legacy", UUID.randomUUID(), "OWNER");
            try (Connection reader = dataSource.getConnection()) {
                reader.setAutoCommit(false);
                assertEquals(1L, JdbcSupport.count(reader, "guilds"));
                executeSql(dataSource, "UPDATE guilds SET motd='later commit'");
                try {
                    new MigrationService(dataSource, config, Clock.systemUTC()).migrate();
                    fail("Expected held read snapshot to prevent a full WAL checkpoint");
                } catch (PersistenceException expected) {
                    assertTrue(expected.getMessage(), expected.getMessage().contains("WAL checkpoint incomplete"));
                }
                reader.rollback();
            }
            assertLegacyTablesUnchanged(dataSource);
            try (Stream<Path> files = Files.list(temporaryFolder.getRoot().toPath())) {
                assertFalse(files.anyMatch(path -> path.getFileName().toString().contains("v3-backup")));
            }
            assertTrue(new MigrationService(dataSource, config, Clock.systemUTC()).migrate().isApplied());
        }
    }

    @Test
    public void migrationStopsIfDatabaseChangesAfterBackupSnapshot() throws Exception {
        Opened opened = openWithoutSchema("backup-race.db");
        try {
            createLegacySchema(opened.dataSource);
            insertLegacyGuild(opened.dataSource, "Legacy", UUID.randomUUID(), "OWNER");
            DataSource concurrentWriter = proxy(DataSource.class, (ignored, method, args) -> {
                Connection connection = opened.dataSource.getConnection();
                return proxy(Connection.class, (wrapped, operation, parameters) -> {
                    Object result = invoke(connection, operation, parameters);
                    if (!"prepareStatement".equals(operation.getName()) || !"VACUUM main INTO ?".equals(parameters[0])) { return result; }
                    return proxy(PreparedStatement.class, (statement, command, sql) -> {
                        Object execution = invoke(result, command, sql);
                        if ("execute".equals(command.getName())) {
                            executeSql(opened.dataSource, "UPDATE guilds SET motd='later commit'");
                        }
                        return execution;
                    });
                });
            });
            try {
                new MigrationService(concurrentWriter, opened.config, Clock.systemUTC()).migrate();
                fail("Expected newly committed data to block migration based on the older snapshot");
            } catch (PersistenceException expected) {
                assertTrue(expected.getCause().getMessage().contains("changed during preflight or backup"));
            }
            assertLegacyTablesUnchanged(opened.dataSource);
        } finally { opened.close(); }
    }

    @Test
    public void migrationRollsBackRenamesAndKeepsBackupWhenSqlFails() throws Exception {
        Opened opened = openWithoutSchema("rollback.db");
        try {
            createLegacySchema(opened.dataSource);
            insertLegacyGuild(opened.dataSource, "Rollback", UUID.randomUUID(), "OWNER");
            DataSource failing = proxy(DataSource.class, (dataSource, method, args) -> {
                Connection connection = opened.dataSource.getConnection();
                return proxy(Connection.class, (ignored, operation, parameters) -> {
                    Object result = invoke(connection, operation, parameters);
                    if (!"createStatement".equals(operation.getName())) { return result; }
                    return proxy(Statement.class, (statement, command, sql) -> {
                        if ("execute".equals(command.getName()) && ((String) sql[0]).startsWith("CREATE TABLE IF NOT EXISTS guild_bank_ledger")) {
                            throw new SQLException("simulated schema write failure");
                        }
                        return invoke(result, command, sql);
                    });
                });
            });
            Path backupDirectory = temporaryFolder.newFolder("rollback-backup").toPath();
            try {
                new MigrationService(failing, opened.config, Clock.systemUTC(), backupDirectory).migrate();
                fail("Expected write failure");
            } catch (PersistenceException expected) {
                assertTrue(expected.getMessage().contains("Pre-migration backup"));
                assertEquals("simulated schema write failure", expected.getCause().getMessage());
            }
            assertLegacyTablesUnchanged(opened.dataSource);
            assertEquals(1L, count(opened.dataSource, "guild_members"));
            try (Stream<Path> files = Files.list(backupDirectory)) {
                assertEquals(1L, files.filter(Files::isRegularFile).count());
            }
        } finally { opened.close(); }
    }

    @Test
    public void mysqlLegacySchemaStopsBeforeAnyTransactionOrDdl() {
        DatabaseMetaData metadata = proxy(DatabaseMetaData.class, (ignored, method, args) -> {
            if ("getDatabaseProductName".equals(method.getName())) { return "MySQL"; }
            if ("getTables".equals(method.getName())) {
                assertEquals("guild_database", args[0]);
                return metadataRow("guilds".equals(args[2]), "guilds", null);
            }
            if ("getColumns".equals(method.getName())) {
                assertEquals("guild_database", args[0]);
                return metadataRow("name".equals(args[3]), "guilds", "name");
            }
            throw new AssertionError("Unexpected metadata call: " + method.getName());
        });
        Connection connection = proxy(Connection.class, (ignored, method, args) -> {
            if ("getMetaData".equals(method.getName())) { return metadata; }
            if ("getCatalog".equals(method.getName())) { return "guild_database"; }
            if ("close".equals(method.getName())) { return null; }
            throw new AssertionError("Legacy MySQL migration attempted " + method.getName());
        });
        DataSource dataSource = proxy(DataSource.class, (ignored, method, args) -> connection);
        try {
            new MigrationService(dataSource).migrate();
            fail("Expected legacy MySQL migration to be blocked");
        } catch (PersistenceException expected) {
            assertTrue(expected.getMessage().contains("MySQL"));
            assertTrue(expected.getMessage().contains("original v3 SQLite"));
        }
    }

    @Test
    public void playerSettingsTogglesPersistAndNicknameRoundTrips() throws Exception {
        Opened opened = open("settings-nickname.db");
        try {
            UUID owner = UUID.randomUUID();
            UUID member = UUID.randomUUID();
            GuildRepository repository = new GuildRepository(opened.dataSource);
            GuildId guildId = repository.create(new Guild(new GuildId(0L), new GuildName("Settings"), owner));
            Guild guild = repository.findById(guildId).get();
            guild.addMember(member);
            guild.setMemberNickname(member, "贡献者");
            repository.save(guild);

            PlayerSettingsService settings = new PlayerSettingsService(new PlayerSettingsRepository(opened.dataSource));
            PlayerSettings invites = settings.toggleOnDatabaseThread(member, PlayerSettingsService.Preference.INVITES);
            PlayerSettings notifications = settings.toggleOnDatabaseThread(member, PlayerSettingsService.Preference.JOIN_NOTIFICATIONS);

            assertFalse(invites.isGuildInvites());
            assertFalse(notifications.isJoinNotifications());
            PlayerSettings reloaded = new PlayerSettingsRepository(opened.dataSource).getOrDefault(member);
            assertFalse(reloaded.isGuildInvites());
            assertFalse(reloaded.isJoinNotifications());
            assertEquals("贡献者", repository.findById(guildId).get().getMember(member).getNickname());
        } finally { opened.close(); }
    }

    @Test
    public void tagColorRoundTripsThroughSqlAndClearingRestoresInlineTag() throws Exception {
        Opened opened = open("tag-color.db");
        try {
            GuildRepository repository = new GuildRepository(opened.dataSource);
            UUID owner = UUID.randomUUID();
            UUID member = UUID.randomUUID();
            Guild guild = new Guild(new GuildId(0L), new GuildName("ColorKeep"), owner);
            guild.addMember(member);
            guild.setTag("&cRed&lTag");
            guild.setTagColor("&b");
            guild.setMotd("&7motd");
            guild.setLevel(3);
            guild.deposit(120L);
            GuildId id = repository.create(guild);

            Guild stored = repository.findById(id).get();
            assertEquals("&b", stored.getTagColor());
            assertEquals("&bRedTag", stored.getTagDisplay());
            assertEquals("&cRed&lTag", stored.getTag());

            stored.setTagColor("&e");
            repository.save(stored);
            Guild recolored = repository.findById(id).get();
            assertEquals("&e", recolored.getTagColor());
            assertEquals("&eRedTag", recolored.getTagDisplay());
            // Unrelated columns are preserved by the update statement.
            assertEquals("&cRed&lTag", recolored.getTag());
            assertEquals("&7motd", recolored.getMotd());
            assertEquals(3, recolored.getLevel());
            assertEquals(120L, recolored.getBankBalance());
            assertTrue(recolored.hasMember(member));
            assertEquals(120L, recolored.getBankBalance());

            recolored.setTagColor("");
            repository.save(recolored);
            Guild cleared = repository.findById(id).get();
            assertEquals("", cleared.getTagColor());
            assertEquals("&cRed&lTag", cleared.getTagDisplay());
            assertTrue(cleared.hasMember(member));
            assertEquals(120L, cleared.getBankBalance());
        } finally { opened.close(); }
    }

    @Test
    public void legacyTagColorValuesAreReadWithoutSchemaChanges() throws Exception {
        Opened opened = openWithoutSchema("legacy-tag-color.db");
        try {
            createLegacySchema(opened.dataSource);
            UUID owner = UUID.randomUUID();
            insertLegacyGuild(opened.dataSource, "LegacyColor", owner, "OWNER");
            new MigrationService(opened.dataSource, opened.config, Clock.systemUTC()).migrate();

            GuildRepository repository = new GuildRepository(opened.dataSource);
            Guild migrated = repository.findByNormalizedName("legacycolor").get();
            assertEquals("&a", migrated.getTagColor());
            assertEquals("&aL", migrated.getTagDisplay());

            // Historic representations that cannot be parsed keep the inline tag formatting.
            executeSql(opened.dataSource, "UPDATE guilds SET tag_color='&k' WHERE guild_id=" + migrated.getId().value());
            Guild unparsed = repository.findById(migrated.getId()).orElseThrow(AssertionError::new);
            assertEquals("", unparsed.getTagColor());
            assertEquals("L", unparsed.getTagDisplay());

            executeSql(opened.dataSource, "UPDATE guilds SET tag_color='YELLOW' WHERE guild_id=" + migrated.getId().value());
            Guild named = repository.findById(migrated.getId()).orElseThrow(AssertionError::new);
            assertEquals("&e", named.getTagColor());
        } finally { opened.close(); }
    }

    @Test
    public void disbandCancelsPendingActivityRewardsAndKeepsSettledTiers() throws Exception {
        Opened opened = open("disband-activity.db");
        try {
            try (Connection connection = opened.dataSource.getConnection()) {
                ActivitySchema.create(connection, DatabaseDialect.SQLITE);
            }
            GuildRepository guilds = new GuildRepository(opened.dataSource);
            UUID owner = UUID.randomUUID();
            GuildId guild = guilds.create(new Guild(new GuildId(0L), new GuildName("Disband"), owner));
            LocalDate day = LocalDate.of(2026, 12, 10);
            GuildActivityRepository ledger = new GuildActivityRepository(opened.dataSource);
            ActivitySettlementResult settlement = ledger.settle(ActivitySettlementRequest.builder(owner, day, 1, guild.value())
                    .intervalMillis(60000L).accumulatedMillis(60000L).dailyTierLimit(4)
                    .reward(new ActivityRewardSpec(ActivityRewardType.MONEY, 10L, "money", "approved-policy"))
                    .build());
            assertTrue(settlement.isApplied());

            guilds.delete(guild);

            assertFalse(guilds.findById(guild).isPresent());
            assertEquals(1, ledger.findProgress(owner, day).get().getSettledTiers());
            ActivityRewardItem item = ledger.listRewardItems(owner, day).get(0);
            assertEquals(ActivityRewardState.FAILED, item.getState());
            assertTrue(item.getDetail().startsWith(ActivityAdminDeleteContributor.CANCEL_MARKER));
            assertFalse(ledger.claimRewardItem(item.getRecordId()));
        } finally {
            opened.close();
        }
    }

    @Test
    public void refusesToBootstrapWhenAdminTablesRemainWithoutGuilds() throws Exception {
        Opened opened = openWithoutSchema("partial-admin.db");
        try {
            try (Connection connection = opened.dataSource.getConnection()) {
                AdminSchema.createSchema(connection, DatabaseDialect.SQLITE);
            }
            MigrationService migration = new MigrationService(opened.dataSource, opened.config, Clock.systemUTC(),
                    null, Collections.singletonList(AdminSchema.extension()));
            try {
                migration.migrate();
                fail("An incomplete database must not be initialized as a new installation");
            } catch (PersistenceException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(AdminSchema.TABLE_AUDIT));
                assertTrue(expected.getMessage(), expected.getMessage().contains("module 'admin'"));
            }
            try (Connection connection = opened.dataSource.getConnection()) {
                assertFalse(JdbcSupport.tableExists(connection, "guilds"));
                assertTrue(JdbcSupport.tableExists(connection, AdminSchema.TABLE_AUDIT));
            }
        } finally {
            opened.close();
        }
    }

    private Opened open(String filename) throws Exception {
        Opened opened = openWithoutSchema(filename);
        new MigrationService(opened.dataSource, opened.config, Clock.systemUTC()).migrate();
        return opened;
    }

    private Opened openWithoutSchema(String filename) throws Exception {
        File file = temporaryFolder.newFile(filename);
        Path path = file.toPath();
        StorageConfig config = StorageConfig.sqlite(path);
        return new Opened(config, DataSourceFactory.create(config));
    }

    private static void createLegacySchema(HikariDataSource dataSource) throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE guilds (name TEXT PRIMARY KEY,tag TEXT,tag_color TEXT,owner TEXT,level INTEGER DEFAULT 0,experience INTEGER DEFAULT 0,daily_experience INTEGER DEFAULT 0,motd TEXT DEFAULT '',public_guild INTEGER DEFAULT 1,created_time INTEGER)");
            statement.execute("CREATE TABLE guild_members (guild_name TEXT,uuid TEXT,role TEXT,joined_time INTEGER,total_contribution INTEGER DEFAULT 0,daily_contribution INTEGER DEFAULT 0,muted INTEGER DEFAULT 0,muted_until INTEGER DEFAULT 0,nickname TEXT,PRIMARY KEY (guild_name,uuid))");
            statement.execute("CREATE TABLE guild_permissions (guild_name TEXT,permission TEXT,level INTEGER,PRIMARY KEY (guild_name,permission))");
            statement.execute("CREATE TABLE guild_banks (guild_name TEXT PRIMARY KEY,balance INTEGER DEFAULT 0)");
            statement.execute("CREATE TABLE player_settings (uuid TEXT PRIMARY KEY,guild_invites INTEGER DEFAULT 1,join_notifications INTEGER DEFAULT 1)");
        }
    }

    private static void insertLegacyGuild(HikariDataSource dataSource, String name, UUID owner, String role) throws Exception {
        try (Connection connection = dataSource.getConnection(); PreparedStatement guild = connection.prepareStatement("INSERT INTO guilds (name,tag,tag_color,owner,level,experience,daily_experience,motd,public_guild,created_time) VALUES (?,?,?,?,?,?,?,?,?,?)"); PreparedStatement member = connection.prepareStatement("INSERT INTO guild_members (guild_name,uuid,role,joined_time,total_contribution,daily_contribution,muted,muted_until,nickname) VALUES (?,?,?,?,?,?,?,?,?)")) {
            guild.setString(1, name); guild.setString(2, "L"); guild.setString(3, "&a"); guild.setString(4, owner.toString()); guild.setInt(5, 1); guild.setLong(6, 9L); guild.setLong(7, 2L); guild.setString(8, "hello"); guild.setBoolean(9, true); guild.setLong(10, 10L); guild.executeUpdate();
            member.setString(1, name); member.setString(2, owner.toString()); member.setString(3, role); member.setLong(4, 11L); member.setLong(5, 12L); member.setLong(6, 3L); member.setBoolean(7, false); member.setLong(8, 0L); member.setString(9, "owner"); member.executeUpdate();
        }
    }

    private static void insertLegacyMember(HikariDataSource dataSource, String guild, UUID player, String role,
                                           boolean muted, long mutedUntil) throws SQLException {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO guild_members (guild_name,uuid,role,muted,muted_until) VALUES (?,?,?,?,?)")) {
            statement.setString(1, guild);
            statement.setString(2, player.toString());
            statement.setString(3, role);
            statement.setBoolean(4, muted);
            statement.setLong(5, mutedUntil);
            statement.executeUpdate();
        }
    }

    private static void executeSql(HikariDataSource dataSource, String... sql) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            for (String command : sql) { statement.executeUpdate(command); }
        }
    }

    private static long count(HikariDataSource dataSource, String table) throws SQLException {
        try (Connection connection = dataSource.getConnection()) { return JdbcSupport.count(connection, table); }
    }

    private static void assertLegacyTablesUnchanged(HikariDataSource dataSource) throws Exception {
        assertTrue(tableHasColumn(dataSource, "guilds", "name"));
        assertFalse(tableHasColumn(dataSource, "guilds", "guild_id"));
        assertFalse(tableExists(dataSource, "guilds_v3_legacy"));
        assertFalse(tableExists(dataSource, "guild_schema_history"));
    }

    private static ResultSet metadataRow(boolean present, String table, String column) {
        return proxy(ResultSet.class, (ignored, method, args) -> {
            if ("next".equals(method.getName())) { return Boolean.valueOf(present); }
            if ("getString".equals(method.getName())) { return "TABLE_NAME".equals(args[0]) ? table : column; }
            if ("close".equals(method.getName())) { return null; }
            throw new AssertionError("Unexpected result-set call: " + method.getName());
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try { return method.invoke(target, args); }
        catch (InvocationTargetException exception) { throw exception.getCause(); }
    }

    private static boolean tableExists(HikariDataSource dataSource, String table) throws Exception {
        try (Connection connection = dataSource.getConnection()) { return JdbcSupport.tableExists(connection, table); }
    }
    private static boolean tableHasColumn(HikariDataSource dataSource, String table, String column) throws Exception {
        try (Connection connection = dataSource.getConnection()) { return JdbcSupport.columnExists(connection, table, column); }
    }

    private static final class Opened {
        private final StorageConfig config;
        private final HikariDataSource dataSource;
        private Opened(StorageConfig config, HikariDataSource dataSource) { this.config = config; this.dataSource = dataSource; }
        private void close() { dataSource.close(); }
    }
}

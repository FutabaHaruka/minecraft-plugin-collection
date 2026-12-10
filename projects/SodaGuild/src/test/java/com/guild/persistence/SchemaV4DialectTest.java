package com.guild.persistence;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.sql.DataSource;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Verifies the dialect-specific DDL and migration guards without a live server. */
public class SchemaV4DialectTest {
    @Test
    public void postgresqlUsesSerialIdentityBooleanColumnsAndNoEngineSuffix() throws Exception {
        List<String> statements = ddl(DatabaseDialect.POSTGRESQL);

        String guilds = table(statements, "guilds");
        assertTrue(guilds, guilds.contains("guild_id BIGSERIAL PRIMARY KEY"));
        assertTrue(guilds, guilds.contains("public_guild BOOLEAN NOT NULL DEFAULT FALSE"));

        String settings = table(statements, "player_settings");
        assertTrue(settings, settings.contains("guild_invites BOOLEAN NOT NULL DEFAULT TRUE"));
        assertTrue(settings, settings.contains("join_notifications BOOLEAN NOT NULL DEFAULT TRUE"));

        String ledger = table(statements, "guild_bank_ledger");
        assertTrue(ledger, ledger.contains("entry_id BIGSERIAL PRIMARY KEY"));

        for (String statement : statements) {
            assertFalse(statement, statement.contains("ENGINE=InnoDB"));
            assertFalse(statement, statement.contains("AUTOINCREMENT"));
            assertFalse(statement, statement.contains("TINYINT"));
        }
    }

    @Test
    public void mysqlFamilyUsesAutoIncrementTinyintAndInnoDb() throws Exception {
        for (DatabaseDialect dialect : new DatabaseDialect[] { DatabaseDialect.MYSQL, DatabaseDialect.MARIADB }) {
            List<String> statements = ddl(dialect);
            String guilds = table(statements, "guilds");
            assertTrue(guilds, guilds.contains("guild_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY"));
            assertTrue(guilds, guilds.contains("public_guild TINYINT(1) NOT NULL DEFAULT 0"));
            assertTrue(guilds, guilds.endsWith("ENGINE=InnoDB"));
            assertTrue(table(statements, "player_settings").contains("guild_invites TINYINT(1) NOT NULL DEFAULT 1"));
        }
    }

    @Test
    public void sqliteKeepsItsOriginalLayout() throws Exception {
        List<String> statements = ddl(DatabaseDialect.SQLITE);
        String guilds = table(statements, "guilds");
        assertTrue(guilds, guilds.contains("guild_id INTEGER PRIMARY KEY AUTOINCREMENT"));
        assertTrue(guilds, guilds.contains("public_guild INTEGER NOT NULL DEFAULT 0"));
        assertTrue(table(statements, "player_settings").contains("guild_invites INTEGER NOT NULL DEFAULT 1"));
        for (String statement : statements) {
            assertFalse(statement, statement.contains("ENGINE=InnoDB"));
        }
    }

    @Test
    public void extensionsAreCreatedAfterTheCoreTables() throws Exception {
        final List<String> created = new ArrayList<String>();
        SchemaExtension extension = new SchemaExtension() {
            @Override public String name() { return "activity"; }
            @Override public void create(Connection connection, DatabaseDialect dialect) {
                created.add(dialect.displayName());
            }
        };
        List<String> statements = ddl(DatabaseDialect.POSTGRESQL, Collections.singletonList(extension));
        assertFalse(statements.isEmpty());
        assertEquals(Collections.singletonList("PostgreSQL"), created);
    }

    @Test
    public void emptyExternalDatabaseIsRejectedUnlessExplicitlyAllowed() {
        try {
            new MigrationService(dataSource("PostgreSQL", false), StorageConfig.postgresql(
                    "localhost", 5432, "guild", "guild", ""), Clock.systemUTC(), null).migrate();
            fail("Expected an empty external database to be rejected");
        } catch (PersistenceException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("PostgreSQL"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("storage.initialize-empty-database"));
        }
    }

    @Test
    public void emptyExternalDatabaseBootstrapsWhenExplicitlyAllowed() throws Exception {
        List<String> statements = new ArrayList<String>();
        DataSource dataSource = dataSource("PostgreSQL", false, statements);
        StorageConfig config = StorageConfig.postgresql("localhost", 5432, "guild", "guild", "")
                .withAllowNewDatabase(true);
        MigrationReport report = new MigrationService(dataSource, config, Clock.systemUTC(), null).migrate();
        assertTrue(report.isApplied());
        String guilds = table(statements, "guilds");
        assertTrue(guilds, guilds.contains("BIGSERIAL PRIMARY KEY"));
    }

    @Test
    public void legacyTablesOnAnExternalBackendStopWithADialectSpecificMessage() {
        for (String product : new String[] { "PostgreSQL", "MariaDB" }) {
            try {
                new MigrationService(dataSource(product, true)).migrate();
                fail("Expected legacy migration to be blocked for " + product);
            } catch (PersistenceException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(product));
                assertTrue(expected.getMessage(), expected.getMessage().contains("original v3 SQLite"));
            }
        }
    }

    @Test
    public void leftoverModuleTablesWithoutGuildsBlockAnEmptyBootstrap() {
        final SchemaExtension extension = new SchemaExtension() {
            @Override public String name() { return "activity"; }
            @Override public void create(Connection connection, DatabaseDialect dialect) { }
            @Override public List<String> tables() { return Collections.singletonList("guild_activity_progress"); }
        };
        try {
            new MigrationService(dataSource("MariaDB", false, new ArrayList<String>(),
                    Collections.singleton("guild_activity_progress")),
                    StorageConfig.mariadb("localhost", 3306, "guild", "guild", "").withAllowNewDatabase(true),
                    Clock.systemUTC(), null, Collections.singletonList(extension)).migrate();
            fail("Expected leftover module tables to block an empty bootstrap");
        } catch (PersistenceException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("guild_activity_progress"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("activity"));
        }
    }

    @Test
    public void postgresqlIdentityInsertUsesReturning() throws Exception {
        final List<String> prepared = new ArrayList<String>();
        final ResultSet idRow = singleRow(7L);
        Connection connection = proxy(Connection.class, new InvocationHandler() {
            @Override public Object invoke(Object ignored, Method method, Object[] args) throws Throwable {
                if ("prepareStatement".equals(method.getName())) {
                    prepared.add((String) args[0]);
                    return statementReturning(idRow);
                }
                if ("getMetaData".equals(method.getName())) { return metadata("PostgreSQL"); }
                throw new AssertionError("Unexpected connection call: " + method.getName());
            }
        });
        long id = JdbcSupport.insertReturningId(connection, DatabaseDialect.POSTGRESQL,
                "INSERT INTO guilds (guild_name) VALUES (?)", "guild_id", new JdbcSupport.Binder() {
                    @Override public void bind(PreparedStatement statement) { }
                });
        assertEquals(7L, id);
        assertEquals(1, prepared.size());
        assertTrue(prepared.get(0), prepared.get(0).endsWith("RETURNING guild_id"));
    }

    private static List<String> ddl(DatabaseDialect dialect) throws SQLException {
        return ddl(dialect, Collections.<SchemaExtension>emptyList());
    }

    private static List<String> ddl(DatabaseDialect dialect, List<SchemaExtension> extensions) throws SQLException {
        final List<String> statements = new ArrayList<String>();
        SchemaV4.create(connectionRecording(statements), dialect, extensions);
        return statements;
    }

    private static String table(List<String> statements, String name) {
        for (String statement : statements) {
            if (statement.contains("CREATE TABLE IF NOT EXISTS " + name + " ")) { return statement; }
        }
        throw new AssertionError("No CREATE TABLE for " + name + " in " + statements);
    }

    private static Connection connectionRecording(final List<String> statements) {
        return proxy(Connection.class, new InvocationHandler() {
            @Override public Object invoke(Object ignored, Method method, Object[] args) {
                if ("createStatement".equals(method.getName())) { return recordingStatement(statements); }
                throw new AssertionError("Unexpected connection call: " + method.getName());
            }
        });
    }

    private static Statement recordingStatement(final List<String> statements) {
        return proxy(Statement.class, new InvocationHandler() {
            @Override public Object invoke(Object ignored, Method method, Object[] args) {
                if ("execute".equals(method.getName())) { statements.add((String) args[0]); return Boolean.FALSE; }
                if ("close".equals(method.getName())) { return null; }
                throw new AssertionError("Unexpected statement call: " + method.getName());
            }
        });
    }

    /**
     * @param legacyGuilds the guilds table exists with a v3 {@code name} column instead of guild_id;
     *                     false means the database is empty
     */
    private static DataSource dataSource(String product, boolean legacyGuilds) {
        return dataSource(product, legacyGuilds, new ArrayList<String>());
    }

    private static DataSource dataSource(final String product, final boolean legacyGuilds,
                                         final List<String> statements) {
        return dataSource(product, legacyGuilds, statements, Collections.<String>emptySet());
    }

    private static DataSource dataSource(final String product, final boolean legacyGuilds,
                                         final List<String> statements, final java.util.Set<String> leftoverTables) {
        final boolean guildsTableExists = legacyGuilds;
        final Connection connection = proxy(Connection.class, new InvocationHandler() {
            @Override public Object invoke(Object ignored, Method method, Object[] args) throws Throwable {
                String name = method.getName();
                if ("getMetaData".equals(name)) { return metadata(product, guildsTableExists, legacyGuilds, leftoverTables); }
                if ("getCatalog".equals(name)) { return "guild"; }
                if ("getAutoCommit".equals(name)) { return Boolean.TRUE; }
                if ("setAutoCommit".equals(name) || "commit".equals(name) || "rollback".equals(name)) { return null; }
                if ("close".equals(name)) { return null; }
                if ("createStatement".equals(name)) { return recordingStatement(statements); }
                if ("prepareStatement".equals(name)) { return statementReturning(singleRow(1L)); }
                throw new AssertionError("Unexpected connection call: " + name);
            }
        });
        return proxy(DataSource.class, new InvocationHandler() {
            @Override public Object invoke(Object ignored, Method method, Object[] args) {
                if ("getConnection".equals(method.getName())) { return connection; }
                throw new AssertionError("Unexpected data source call: " + method.getName());
            }
        });
    }

    private static DatabaseMetaData metadata(final String product) {
        return metadata(product, false, false, Collections.<String>emptySet());
    }

    private static DatabaseMetaData metadata(final String product, final boolean guildsTableExists,
                                             final boolean legacyColumns, final java.util.Set<String> leftoverTables) {
        return proxy(DatabaseMetaData.class, new InvocationHandler() {
            @Override public Object invoke(Object ignored, Method method, Object[] args) {
                String name = method.getName();
                if ("getDatabaseProductName".equals(name)) { return product; }
                if ("getTables".equals(name)) {
                    String table = (String) args[2];
                    boolean present = guildsTableExists && "guilds".equalsIgnoreCase(table);
                    for (String leftover : leftoverTables) {
                        present = present || leftover.equalsIgnoreCase(table);
                    }
                    return metadataRows(present, table, null);
                }
                if ("getColumns".equals(name)) {
                    String table = (String) args[2];
                    String column = (String) args[3];
                    // A v3 layout has guilds.name; a v4 layout has guilds.guild_id.
                    boolean present = guildsTableExists && "guilds".equalsIgnoreCase(table)
                            && (legacyColumns ? "name".equalsIgnoreCase(column) : "guild_id".equalsIgnoreCase(column));
                    return metadataRows(present, table, column);
                }
                throw new AssertionError("Unexpected metadata call: " + name);
            }
        });
    }

    private static ResultSet metadataRows(final boolean present, final String table, final String column) {
        return proxy(ResultSet.class, new InvocationHandler() {
            @Override public Object invoke(Object ignored, Method method, Object[] args) {
                String name = method.getName();
                if ("next".equals(name)) { return Boolean.valueOf(present); }
                if ("getString".equals(name)) { return "TABLE_NAME".equals(args[0]) ? table : column; }
                if ("close".equals(name)) { return null; }
                throw new AssertionError("Unexpected result-set call: " + name);
            }
        });
    }

    private static ResultSet singleRow(final long value) {
        return proxy(ResultSet.class, new InvocationHandler() {
            private boolean read;
            @Override public Object invoke(Object ignored, Method method, Object[] args) {
                String name = method.getName();
                if ("next".equals(name)) {
                    if (read) { return Boolean.FALSE; }
                    read = true;
                    return Boolean.TRUE;
                }
                if ("getLong".equals(name)) { return Long.valueOf(value); }
                if ("close".equals(name)) { return null; }
                throw new AssertionError("Unexpected result-set call: " + name);
            }
        });
    }

    private static PreparedStatement statementReturning(final ResultSet rows) {
        return proxy(PreparedStatement.class, new InvocationHandler() {
            @Override public Object invoke(Object ignored, Method method, Object[] args) {
                String name = method.getName();
                if (name.startsWith("set")) { return null; }
                if ("executeQuery".equals(name)) { return rows; }
                if ("executeUpdate".equals(name)) { return Integer.valueOf(1); }
                if ("getGeneratedKeys".equals(name)) { return rows; }
                if ("close".equals(name)) { return null; }
                throw new AssertionError("Unexpected prepared-statement call: " + name);
            }
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }
}

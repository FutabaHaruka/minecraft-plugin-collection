package com.guild.persistence;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DatabaseDialectTest {
    @Test
    public void detectsEverySupportedProduct() throws Exception {
        assertEquals(DatabaseDialect.SQLITE, DatabaseDialect.detect(connection("SQLite")));
        assertEquals(DatabaseDialect.MYSQL, DatabaseDialect.detect(connection("MySQL")));
        assertEquals(DatabaseDialect.MARIADB, DatabaseDialect.detect(connection("MariaDB")));
        assertEquals(DatabaseDialect.POSTGRESQL, DatabaseDialect.detect(connection("PostgreSQL")));
    }

    @Test
    public void unknownProductIsRejectedWithItsName() throws Exception {
        try {
            DatabaseDialect.detect(connection("H2"));
            fail("Expected unsupported product to be rejected");
        } catch (SQLException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("H2"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("PostgreSQL"));
        }
    }

    @Test
    public void identityColumnMatchesEachBackend() {
        assertEquals("INTEGER PRIMARY KEY AUTOINCREMENT", DatabaseDialect.SQLITE.autoIncrementIdColumn());
        assertEquals("BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY", DatabaseDialect.MYSQL.autoIncrementIdColumn());
        assertEquals("BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY", DatabaseDialect.MARIADB.autoIncrementIdColumn());
        assertEquals("BIGSERIAL PRIMARY KEY", DatabaseDialect.POSTGRESQL.autoIncrementIdColumn());
    }

    @Test
    public void booleanStorageAndDefaultsMatchEachBackend() {
        assertEquals("INTEGER", DatabaseDialect.SQLITE.booleanType());
        assertEquals("TINYINT(1)", DatabaseDialect.MYSQL.booleanType());
        assertEquals("TINYINT(1)", DatabaseDialect.MARIADB.booleanType());
        assertEquals("BOOLEAN", DatabaseDialect.POSTGRESQL.booleanType());

        assertEquals("0", DatabaseDialect.SQLITE.booleanLiteral(false));
        assertEquals("1", DatabaseDialect.SQLITE.booleanLiteral(true));
        // PostgreSQL rejects DEFAULT 0/1 on a BOOLEAN column.
        assertEquals("FALSE", DatabaseDialect.POSTGRESQL.booleanLiteral(false));
        assertEquals("TRUE", DatabaseDialect.POSTGRESQL.booleanLiteral(true));
    }

    @Test
    public void tableOptionsOnlyApplyToTheMySqlFamily() {
        assertEquals("", DatabaseDialect.SQLITE.createTableSuffix());
        assertEquals(" ENGINE=InnoDB", DatabaseDialect.MYSQL.createTableSuffix());
        assertEquals(" ENGINE=InnoDB", DatabaseDialect.MARIADB.createTableSuffix());
        assertEquals("", DatabaseDialect.POSTGRESQL.createTableSuffix());
    }

    @Test
    public void upsertsUseTheBackendConflictClause() {
        assertTrue(DatabaseDialect.SQLITE.upsertBankSql().contains("ON CONFLICT(guild_id) DO UPDATE SET balance=excluded.balance"));
        assertTrue(DatabaseDialect.POSTGRESQL.upsertBankSql().contains("ON CONFLICT(guild_id) DO UPDATE SET balance=excluded.balance"));
        assertTrue(DatabaseDialect.MYSQL.upsertBankSql().contains("ON DUPLICATE KEY UPDATE balance=VALUES(balance)"));
        assertTrue(DatabaseDialect.MARIADB.upsertBankSql().contains("ON DUPLICATE KEY UPDATE balance=VALUES(balance)"));

        assertTrue(DatabaseDialect.SQLITE.upsertPlayerSettingsSql().contains("ON CONFLICT(player_uuid) DO UPDATE SET guild_invites=excluded.guild_invites"));
        assertTrue(DatabaseDialect.POSTGRESQL.upsertPlayerSettingsSql().contains("ON CONFLICT(player_uuid) DO UPDATE SET guild_invites=excluded.guild_invites"));
        assertTrue(DatabaseDialect.MYSQL.upsertPlayerSettingsSql().contains("ON DUPLICATE KEY UPDATE guild_invites=VALUES(guild_invites)"));
        assertTrue(DatabaseDialect.MARIADB.upsertPlayerSettingsSql().contains("ON DUPLICATE KEY UPDATE guild_invites=VALUES(guild_invites)"));
    }

    @Test
    public void rowLockingIsSkippedOnlyForSqlite() {
        assertEquals("", DatabaseDialect.SQLITE.selectForUpdateSuffix());
        assertEquals(" FOR UPDATE", DatabaseDialect.MYSQL.selectForUpdateSuffix());
        assertEquals(" FOR UPDATE", DatabaseDialect.MARIADB.selectForUpdateSuffix());
        assertEquals(" FOR UPDATE", DatabaseDialect.POSTGRESQL.selectForUpdateSuffix());

        assertFalse(DatabaseDialect.SQLITE.locksParentRowBeforeBalanceUpsert());
        assertTrue(DatabaseDialect.MYSQL.locksParentRowBeforeBalanceUpsert());
        assertTrue(DatabaseDialect.MARIADB.locksParentRowBeforeBalanceUpsert());
        assertTrue(DatabaseDialect.POSTGRESQL.locksParentRowBeforeBalanceUpsert());
    }

    @Test
    public void onlySqliteReportsExactUpsertRowCounts() {
        assertTrue(DatabaseDialect.SQLITE.expectsSingleRowUpsertCount());
        // MySQL-family upserts report 2 for an update and 0 for an unchanged row.
        assertFalse(DatabaseDialect.MYSQL.expectsSingleRowUpsertCount());
        assertFalse(DatabaseDialect.MARIADB.expectsSingleRowUpsertCount());
        assertFalse(DatabaseDialect.POSTGRESQL.expectsSingleRowUpsertCount());
    }

    @Test
    public void storageTypeKeysRoundTripThroughConfigValues() {
        for (StorageConfig.Type type : StorageConfig.Type.values()) {
            assertEquals(type, StorageConfig.Type.fromKey(type.key()));
            assertEquals(type, StorageConfig.Type.fromKey(" " + type.key().toUpperCase(java.util.Locale.ROOT) + " "));
        }
        assertEquals(null, StorageConfig.Type.fromKey("postgres"));
        assertEquals(null, StorageConfig.Type.fromKey(null));
    }

    private static Connection connection(final String product) {
        final DatabaseMetaData metadata = proxy(DatabaseMetaData.class, new InvocationHandler() {
            @Override public Object invoke(Object ignored, Method method, Object[] args) {
                if ("getDatabaseProductName".equals(method.getName())) { return product; }
                throw new AssertionError("Unexpected metadata call: " + method.getName());
            }
        });
        return proxy(Connection.class, new InvocationHandler() {
            @Override public Object invoke(Object ignored, Method method, Object[] args) {
                if ("getMetaData".equals(method.getName())) { return metadata; }
                if ("close".equals(method.getName())) { return null; }
                throw new AssertionError("Unexpected connection call: " + method.getName());
            }
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }
}

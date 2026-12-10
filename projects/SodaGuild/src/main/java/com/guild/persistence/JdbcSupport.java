package com.guild.persistence;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sql.DataSource;

public final class JdbcSupport {
    /** Sets the parameters of an insert statement; used by {@link #insertReturningId}. */
    public interface Binder { void bind(PreparedStatement statement) throws SQLException; }

    public interface Transaction<T> { T run(Connection connection, DatabaseDialect dialect) throws SQLException; }

    private JdbcSupport() { }

    public static <T> T inTransaction(DataSource dataSource, Transaction<T> action) {
        T result = null;
        boolean committed = false;
        try (Connection connection = dataSource.getConnection()) {
            DatabaseDialect dialect = DatabaseDialect.detect(connection);
            connection.setAutoCommit(false);
            try {
                result = action.run(connection, dialect);
            } catch (RuntimeException | SQLException exception) {
                rollback(connection, exception);
                throw exception;
            }
            try {
                connection.commit();
                committed = true;
            } catch (RuntimeException | SQLException exception) {
                rollback(connection, exception);
                throw new PersistenceException.CommitUncertainException(exception);
            }
        } catch (RuntimeException | SQLException exception) {
            if (!committed) {
                if (exception instanceof RuntimeException) { throw (RuntimeException) exception; }
                throw new PersistenceException("Database transaction failed", exception);
            }
            Logger.getLogger(JdbcSupport.class.getName()).log(Level.WARNING, "Could not close database connection after a confirmed commit", exception);
        }
        return result;
    }

    /**
     * Inserts one row and returns its generated identifier. PostgreSQL needs an explicit
     * {@code RETURNING} clause because its {@code getGeneratedKeys()} result describes the whole row.
     */
    public static long insertReturningId(Connection connection, DatabaseDialect dialect, String insertSql,
                                         String idColumn, Binder binder) throws SQLException {
        if (dialect == DatabaseDialect.POSTGRESQL) {
            try (PreparedStatement statement = connection.prepareStatement(insertSql + " RETURNING " + idColumn)) {
                binder.bind(statement);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        throw new SQLException("Insert returned no generated identifier");
                    }
                    return rows.getLong(1);
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(insertSql, Statement.RETURN_GENERATED_KEYS)) {
            binder.bind(statement);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Insert affected an unexpected number of rows");
            }
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("Insert returned no generated identifier");
                }
                return keys.getLong(1);
            }
        }
    }

    public static boolean tableExists(Connection connection, String table) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        try (ResultSet result = metadata.getTables(connection.getCatalog(), null, table, new String[] { "TABLE" })) {
            while (result.next()) {
                if (table.equalsIgnoreCase(result.getString("TABLE_NAME"))) { return true; }
            }
            return false;
        }
    }

    public static boolean columnExists(Connection connection, String table, String column) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        try (ResultSet result = metadata.getColumns(connection.getCatalog(), null, table, column)) {
            while (result.next()) {
                if (table.equalsIgnoreCase(result.getString("TABLE_NAME")) && column.equalsIgnoreCase(result.getString("COLUMN_NAME"))) { return true; }
            }
            return false;
        }
    }

    public static long count(Connection connection, String table) throws SQLException {
        Statement statement = connection.createStatement();
        try {
            ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM " + table);
            try {
                return result.next() ? result.getLong(1) : 0L;
            } finally {
                result.close();
            }
        } finally {
            statement.close();
        }
    }

    private static void rollback(Connection connection, Exception ignored) {
        try {
            connection.rollback();
        } catch (RuntimeException | SQLException rollbackException) {
            if (rollbackException != ignored) { ignored.addSuppressed(rollbackException); }
        }
    }
}

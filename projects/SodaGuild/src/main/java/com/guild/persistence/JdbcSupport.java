package com.guild.persistence;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sql.DataSource;

final class JdbcSupport {
    interface Transaction<T> { T run(Connection connection, DatabaseDialect dialect) throws SQLException; }

    private JdbcSupport() { }

    static <T> T inTransaction(DataSource dataSource, Transaction<T> action) {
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

    static boolean tableExists(Connection connection, String table) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        try (ResultSet result = metadata.getTables(connection.getCatalog(), null, table, new String[] { "TABLE" })) {
            while (result.next()) {
                if (table.equalsIgnoreCase(result.getString("TABLE_NAME"))) { return true; }
            }
            return false;
        }
    }

    static boolean columnExists(Connection connection, String table, String column) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        try (ResultSet result = metadata.getColumns(connection.getCatalog(), null, table, column)) {
            while (result.next()) {
                if (table.equalsIgnoreCase(result.getString("TABLE_NAME")) && column.equalsIgnoreCase(result.getString("COLUMN_NAME"))) { return true; }
            }
            return false;
        }
    }

    static long count(Connection connection, String table) throws SQLException {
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

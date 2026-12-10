package com.guild.persistence.snapshot;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * JDBC metadata helpers shared by the snapshot reader and loader.
 *
 * <p>Every table and column identifier used in generated SQL is obtained from driver
 * metadata and then re-validated against {@link #IDENTIFIER} before it is concatenated
 * into a statement. Values are always bound as parameters, so a snapshot can never
 * contribute SQL syntax.
 */
final class SnapshotJdbc {
    static final String IDENTIFIER = "[A-Za-z0-9_]{1,64}";

    private SnapshotJdbc() { }

    static boolean tableExists(Connection connection, String table) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        String[] types = { "TABLE" };
        ResultSet rows = metadata.getTables(connection.getCatalog(), null, table, types);
        try {
            while (rows.next()) {
                if (table.equalsIgnoreCase(rows.getString("TABLE_NAME"))) {
                    return true;
                }
            }
        } finally {
            rows.close();
        }
        rows = metadata.getTables(connection.getCatalog(), null, table.toUpperCase(java.util.Locale.ROOT), types);
        try {
            while (rows.next()) {
                if (table.equalsIgnoreCase(rows.getString("TABLE_NAME"))) {
                    return true;
                }
            }
        } finally {
            rows.close();
        }
        return false;
    }

    /** Columns in declared order, as reported by the driver. */
    static List<Column> columns(Connection connection, String table) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        List<Column> columns = new ArrayList<Column>();
        ResultSet rows = metadata.getColumns(connection.getCatalog(), null, table, null);
        try {
            while (rows.next()) {
                if (!table.equalsIgnoreCase(rows.getString("TABLE_NAME"))) {
                    continue;
                }
                columns.add(new Column(rows.getString("COLUMN_NAME"), rows.getInt("DATA_TYPE"),
                        rows.getString("TYPE_NAME"), rows.getInt("ORDINAL_POSITION"),
                        "YES".equalsIgnoreCase(rows.getString("IS_NULLABLE")),
                        "YES".equalsIgnoreCase(rows.getString("IS_AUTOINCREMENT"))));
            }
        } finally {
            rows.close();
        }
        if (columns.isEmpty()) {
            ResultSet upper = metadata.getColumns(connection.getCatalog(), null,
                    table.toUpperCase(java.util.Locale.ROOT), null);
            try {
                while (upper.next()) {
                    if (!table.equalsIgnoreCase(upper.getString("TABLE_NAME"))) {
                        continue;
                    }
                    columns.add(new Column(upper.getString("COLUMN_NAME"), upper.getInt("DATA_TYPE"),
                            upper.getString("TYPE_NAME"), upper.getInt("ORDINAL_POSITION"),
                            "YES".equalsIgnoreCase(upper.getString("IS_NULLABLE")),
                            "YES".equalsIgnoreCase(upper.getString("IS_AUTOINCREMENT"))));
                }
            } finally {
                upper.close();
            }
        }
        Collections.sort(columns, new Comparator<Column>() {
            @Override public int compare(Column left, Column right) {
                return Integer.compare(left.ordinal, right.ordinal);
            }
        });
        for (Column column : columns) {
            requireIdentifier(column.name, "column");
        }
        return columns;
    }

    /** Primary key columns in key order; empty when the table has no declared key. */
    static List<String> primaryKey(Connection connection, String table) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        List<Column> keyed = new ArrayList<Column>();
        ResultSet rows = metadata.getPrimaryKeys(connection.getCatalog(), null, table);
        try {
            while (rows.next()) {
                if (!table.equalsIgnoreCase(rows.getString("TABLE_NAME"))) {
                    continue;
                }
                keyed.add(new Column(rows.getString("COLUMN_NAME"), Types.OTHER, "", rows.getInt("KEY_SEQ"), true, false));
            }
        } finally {
            rows.close();
        }
        Collections.sort(keyed, new Comparator<Column>() {
            @Override public int compare(Column left, Column right) {
                return Integer.compare(left.ordinal, right.ordinal);
            }
        });
        List<String> keys = new ArrayList<String>(keyed.size());
        for (Column column : keyed) {
            requireIdentifier(column.name, "key column");
            keys.add(column.name);
        }
        return keys;
    }

    /** Foreign keys declared on {@code table}, used to verify a loaded snapshot. */
    static List<ForeignKey> importedKeys(Connection connection, String table) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        List<ForeignKey> keys = new ArrayList<ForeignKey>();
        ResultSet rows = metadata.getImportedKeys(connection.getCatalog(), null, table);
        try {
            while (rows.next()) {
                if (!table.equalsIgnoreCase(rows.getString("FKTABLE_NAME"))) {
                    continue;
                }
                String childColumn = rows.getString("FKCOLUMN_NAME");
                String parentTable = rows.getString("PKTABLE_NAME");
                String parentColumn = rows.getString("PKCOLUMN_NAME");
                if (childColumn == null || parentTable == null || parentColumn == null) {
                    continue;
                }
                requireIdentifier(childColumn, "foreign key column");
                requireIdentifier(parentTable, "referenced table");
                requireIdentifier(parentColumn, "referenced column");
                keys.add(new ForeignKey(childColumn, parentTable, parentColumn));
            }
        } finally {
            rows.close();
        }
        return keys;
    }

    static long count(Connection connection, String table) throws SQLException {
        requireIdentifier(table, "table");
        Statement statement = connection.createStatement();
        try {
            ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + table);
            try {
                return rows.next() ? rows.getLong(1) : 0L;
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
    }

    /** Reads one value in the snapshot's restricted value domain. */
    static Object readValue(ResultSet rows, int index, int jdbcType) throws SQLException {
        switch (jdbcType) {
            case Types.BOOLEAN:
                boolean flag = rows.getBoolean(index);
                return rows.wasNull() ? null : Boolean.valueOf(flag);
            case Types.BIT:
                boolean bit = rows.getBoolean(index);
                return rows.wasNull() ? null : Boolean.valueOf(bit);
            case Types.TINYINT:
            case Types.SMALLINT:
            case Types.INTEGER:
            case Types.BIGINT:
                long number = rows.getLong(index);
                return rows.wasNull() ? null : Long.valueOf(number);
            default:
                String text = rows.getString(index);
                return rows.wasNull() ? null : text;
        }
    }

    /** True when the driver reports a character column that can hold a redacted placeholder. */
    static boolean isTextual(Column column) {
        switch (column.jdbcType) {
            case Types.CHAR:
            case Types.VARCHAR:
            case Types.LONGVARCHAR:
            case Types.NCHAR:
            case Types.NVARCHAR:
            case Types.LONGNVARCHAR:
            case Types.CLOB:
                return true;
            default:
                return false;
        }
    }

    static void requireIdentifier(String value, String role) {
        if (value == null || !value.matches(IDENTIFIER)) {
            throw new SnapshotException("数据库返回的 " + role + " 标识符不合法: " + value);
        }
    }

    static void closeQuietly(PreparedStatement statement) {
        if (statement == null) {
            return;
        }
        try {
            statement.close();
        } catch (SQLException ignored) {
            // The caller is already unwinding a failure.
        }
    }

    static final class Column {
        private final String name;
        private final int jdbcType;
        private final String typeName;
        private final int ordinal;
        private final boolean nullable;
        private final boolean autoIncrement;

        private Column(String name, int jdbcType, String typeName, int ordinal, boolean nullable,
                       boolean autoIncrement) {
            this.name = name;
            this.jdbcType = jdbcType;
            this.typeName = typeName;
            this.ordinal = ordinal;
            this.nullable = nullable;
            this.autoIncrement = autoIncrement;
        }

        String getName() { return name; }
        int getJdbcType() { return jdbcType; }
        String getTypeName() { return typeName; }
        boolean isNullable() { return nullable; }
        boolean isAutoIncrement() { return autoIncrement; }
    }

    static final class ForeignKey {
        private final String childColumn;
        private final String parentTable;
        private final String parentColumn;

        private ForeignKey(String childColumn, String parentTable, String parentColumn) {
            this.childColumn = childColumn;
            this.parentTable = parentTable;
            this.parentColumn = parentColumn;
        }

        String getChildColumn() { return childColumn; }
        String getParentTable() { return parentTable; }
        String getParentColumn() { return parentColumn; }
    }
}

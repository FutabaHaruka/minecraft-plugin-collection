package com.guild.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;

/** Safe reporting-only database inspection surface. */
public final class DatabaseDiagnostics {
    private final DataSource dataSource;
    public DatabaseDiagnostics(DataSource dataSource) {
        if (dataSource == null) { throw new NullPointerException("dataSource"); }
        this.dataSource = dataSource;
    }

    public IntegrityReport inspect() {
        try (Connection connection = dataSource.getConnection()) {
            long guilds = JdbcSupport.count(connection, "guilds");
            long members = JdbcSupport.count(connection, "guild_members");
            long banks = JdbcSupport.count(connection, "guild_banks");
            List<String> violations = new ArrayList<String>();
            addRows(violations, connection, "SELECT g.guild_id FROM guilds g LEFT JOIN guild_members m ON m.guild_id=g.guild_id AND m.player_uuid=g.guild_owner AND m.role='OWNER' WHERE m.player_uuid IS NULL", "guild has no matching OWNER member: ");
            addRows(violations, connection, "SELECT player_uuid FROM guild_members GROUP BY player_uuid HAVING COUNT(*) > 1", "player has multiple memberships: ");
            addRows(violations, connection, "SELECT m.player_uuid FROM guild_members m LEFT JOIN guilds g ON g.guild_id=m.guild_id WHERE g.guild_id IS NULL", "orphan member: ");
            if (DatabaseDialect.detect(connection) == DatabaseDialect.SQLITE) {
                Statement statement = connection.createStatement();
                try {
                    ResultSet rows = statement.executeQuery("PRAGMA foreign_key_check");
                    try {
                        while (rows.next()) { violations.add("foreign key violation in " + rows.getString(1)); }
                    } finally { rows.close(); }
                } finally { statement.close(); }
            }
            return new IntegrityReport(guilds, members, banks, violations);
        } catch (SQLException exception) { throw new PersistenceException("Could not inspect database integrity", exception); }
    }

    private static void addRows(List<String> violations, Connection connection, String sql, String prefix) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            ResultSet rows = statement.executeQuery();
            try { while (rows.next()) { violations.add(prefix + rows.getString(1)); } } finally { rows.close(); }
        } finally { statement.close(); }
    }
}

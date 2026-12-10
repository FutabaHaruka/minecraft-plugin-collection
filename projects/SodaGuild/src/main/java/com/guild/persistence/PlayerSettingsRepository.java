package com.guild.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

/** CRUD adapter for player notification settings. */
public final class PlayerSettingsRepository {
    private final DataSource dataSource;
    public PlayerSettingsRepository(DataSource dataSource) {
        if (dataSource == null) { throw new NullPointerException("dataSource"); }
        this.dataSource = dataSource;
    }

    public Optional<PlayerSettings> find(UUID playerId) {
        if (playerId == null) { throw new NullPointerException("playerId"); }
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement("SELECT guild_invites,join_notifications FROM player_settings WHERE player_uuid=?")) {
            statement.setString(1, playerId.toString());
            ResultSet rows = statement.executeQuery();
            try {
                return rows.next() ? Optional.of(new PlayerSettings(playerId, rows.getBoolean(1), rows.getBoolean(2))) : Optional.<PlayerSettings>empty();
            } finally { rows.close(); }
        } catch (SQLException exception) { throw new PersistenceException("Could not read player settings", exception); }
    }

    public PlayerSettings getOrDefault(UUID playerId) {
        Optional<PlayerSettings> found = find(playerId);
        return found.isPresent() ? found.get() : new PlayerSettings(playerId, true, true);
    }

    public void save(final PlayerSettings settings) {
        if (settings == null) { throw new NullPointerException("settings"); }
        JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Void>() {
            @Override public Void run(Connection connection, DatabaseDialect dialect) throws SQLException {
                PreparedStatement statement = connection.prepareStatement(dialect.upsertPlayerSettingsSql());
                try {
                    statement.setString(1, settings.getPlayerId().toString());
                    statement.setBoolean(2, settings.isGuildInvites());
                    statement.setBoolean(3, settings.isJoinNotifications());
                    statement.setLong(4, System.currentTimeMillis());
                    statement.executeUpdate();
                } finally { statement.close(); }
                return null;
            }
        });
    }

    public boolean delete(UUID playerId) {
        if (playerId == null) { throw new NullPointerException("playerId"); }
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement("DELETE FROM player_settings WHERE player_uuid=?")) {
            statement.setString(1, playerId.toString());
            return statement.executeUpdate() == 1;
        } catch (SQLException exception) { throw new PersistenceException("Could not delete player settings", exception); }
    }
}

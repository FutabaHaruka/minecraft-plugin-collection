package com.guild.persistence;

import com.guild.core.GuildId;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import javax.sql.DataSource;

/** Minimal balance and append-only ledger operations. */
public final class GuildBankRepository {
    private final DataSource dataSource;

    public GuildBankRepository(DataSource dataSource) { this.dataSource = require(dataSource, "dataSource"); }

    public OptionalLong getBalance(GuildId guildId) {
        require(guildId, "guildId");
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement("SELECT balance FROM guild_banks WHERE guild_id=?")) {
            statement.setLong(1, guildId.value());
            ResultSet rows = statement.executeQuery();
            try { return rows.next() ? OptionalLong.of(rows.getLong(1)) : OptionalLong.empty(); } finally { rows.close(); }
        } catch (SQLException exception) { throw new PersistenceException("Could not read guild bank", exception); }
    }

    /** Atomically changes balance and emits its ledger entry. Negative resulting balances are rejected. */
    public long apply(final GuildId guildId, final long amount, final UUID actorId, final String reason) {
        require(guildId, "guildId");
        return JdbcSupport.inTransaction(dataSource, new JdbcSupport.Transaction<Long>() {
            @Override public Long run(Connection connection, DatabaseDialect dialect) throws SQLException {
                long current = lockedBalance(connection, dialect, guildId.value());
                long next;
                try {
                    next = Math.addExact(current, amount);
                } catch (ArithmeticException exception) {
                    throw new IllegalArgumentException("Bank balance would be invalid", exception);
                }
                if (current < 0L || next < 0L) {
                    throw new IllegalArgumentException("Bank balance would be invalid");
                }
                long now = System.currentTimeMillis();
                PreparedStatement bank = connection.prepareStatement(dialect.upsertBankSql());
                try {
                    bank.setLong(1, guildId.value());
                    bank.setLong(2, next);
                    bank.setLong(3, now);
                    int affected = bank.executeUpdate();
                    if (dialect.expectsSingleRowUpsertCount() && affected != 1) {
                        throw new SQLException("Balance upsert affected an unexpected number of rows");
                    }
                } finally { bank.close(); }
                PreparedStatement ledger = connection.prepareStatement("INSERT INTO guild_bank_ledger (guild_id,actor_uuid,amount,balance_after,reason,created_at) VALUES (?,?,?,?,?,?)");
                try {
                    ledger.setLong(1, guildId.value());
                    ledger.setString(2, actorId == null ? null : actorId.toString());
                    ledger.setLong(3, amount); ledger.setLong(4, next); ledger.setString(5, reason); ledger.setLong(6, now);
                    if (ledger.executeUpdate() != 1) { throw new SQLException("Ledger insert affected an unexpected number of rows"); }
                } finally { ledger.close(); }
                return Long.valueOf(next);
            }
        }).longValue();
    }

    public List<BankLedgerEntry> listLedger(GuildId guildId, int limit) {
        require(guildId, "guildId");
        if (limit < 1 || limit > 1000) { throw new IllegalArgumentException("limit must be 1..1000"); }
        List<BankLedgerEntry> entries = new ArrayList<BankLedgerEntry>();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement("SELECT entry_id,actor_uuid,amount,balance_after,reason,created_at FROM guild_bank_ledger WHERE guild_id=? ORDER BY entry_id DESC LIMIT ?")) {
            statement.setLong(1, guildId.value()); statement.setInt(2, limit);
            ResultSet rows = statement.executeQuery();
            try {
                while (rows.next()) {
                    String actor = rows.getString(2);
                    entries.add(new BankLedgerEntry(rows.getLong(1), guildId, actor == null ? null : UUID.fromString(actor), rows.getLong(3), rows.getLong(4), rows.getString(5), Instant.ofEpochMilli(rows.getLong(6))));
                }
            } finally { rows.close(); }
            return entries;
        } catch (SQLException exception) { throw new PersistenceException("Could not read bank ledger", exception); }
    }

    private long lockedBalance(Connection connection, DatabaseDialect dialect, long guildId) throws SQLException {
        if (dialect.locksParentRowBeforeBalanceUpsert()) {
            // Lock the existing parent row so first writes are serialized even when the balance row is absent.
            try (PreparedStatement parent = connection.prepareStatement(
                    "SELECT guild_id FROM guilds WHERE guild_id=?" + dialect.selectForUpdateSuffix())) {
                parent.setLong(1, guildId);
                try (ResultSet rows = parent.executeQuery()) {
                    if (!rows.next()) { throw new SQLException("Guild does not exist: " + guildId); }
                }
            }
        }
        String lock = dialect.selectForUpdateSuffix();
        PreparedStatement statement = connection.prepareStatement("SELECT balance FROM guild_banks WHERE guild_id=?" + lock);
        try {
            statement.setLong(1, guildId);
            ResultSet rows = statement.executeQuery();
            try { return rows.next() ? rows.getLong(1) : 0L; } finally { rows.close(); }
        } finally { statement.close(); }
    }

    private static <T> T require(T value, String name) { if (value == null) { throw new NullPointerException(name); } return value; }
}

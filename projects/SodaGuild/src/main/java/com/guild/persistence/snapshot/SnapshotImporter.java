package com.guild.persistence.snapshot;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/**
 * Inspects a snapshot against a target database and loads it into an empty one.
 *
 * <p>Two properties are enforced unconditionally:
 * <ul>
 *   <li><b>No in-place replacement.</b> A load requires every allowlisted table in the
 *       target to be empty. Replacing live data is done by exporting, pointing the storage
 *       configuration at a new empty database, loading there and cutting over manually, so
 *       a failed load can never damage the database the server is serving from.</li>
 *   <li><b>One transaction.</b> Every row, the count verification and the referential
 *       checks happen in a single transaction; any failure rolls the whole load back and
 *       the target is left exactly as it was.</li>
 * </ul>
 *
 * <p>Identifiers in generated SQL always come from driver metadata and are re-validated
 * before use; row values are always bound as parameters.
 */
public final class SnapshotImporter {
    private static final int BATCH_SIZE = 500;

    private final SnapshotTables tables;
    private final Clock clock;

    public SnapshotImporter(SnapshotTables tables, Clock clock) {
        if (tables == null || clock == null) {
            throw new NullPointerException(tables == null ? "tables" : "clock");
        }
        this.tables = tables;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ status

    /** Read-only description of a database, including which allowlisted tables it has. */
    public SnapshotStorageStatus status(DataSource target) {
        try (Connection connection = target.getConnection()) {
            return status(connection);
        } catch (SQLException exception) {
            throw new SnapshotException("无法连接目标数据库: " + exception.getMessage(), exception);
        }
    }

    private SnapshotStorageStatus status(Connection connection) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        String product = metadata.getDatabaseProductName();
        SnapshotDialect dialect = SnapshotDialect.fromProductName(product);
        boolean schemaPresent = SnapshotJdbc.tableExists(connection, SnapshotTables.GUILDS)
                && columnExists(connection, SnapshotTables.GUILDS, "guild_id");
        Map<String, Long> counts = new LinkedHashMap<String, Long>();
        List<String> missing = new ArrayList<String>();
        long total = 0L;
        for (SnapshotTable table : tables.asList()) {
            if (!SnapshotJdbc.tableExists(connection, table.getName())) {
                missing.add(table.getName());
                continue;
            }
            long count = SnapshotJdbc.count(connection, table.getName());
            counts.put(table.getName(), Long.valueOf(count));
            total += count;
        }
        boolean schemaHistoryPresent = SnapshotJdbc.tableExists(connection, "guild_schema_history");
        Integer schemaVersion = schemaVersion(connection);
        return new SnapshotStorageStatus(product, dialect, schemaPresent, total == 0L, schemaVersion,
                schemaHistoryPresent, counts, missing);
    }

    private static boolean columnExists(Connection connection, String table, String column) throws SQLException {
        for (SnapshotJdbc.Column candidate : SnapshotJdbc.columns(connection, table)) {
            if (candidate.getName().equalsIgnoreCase(column)) {
                return true;
            }
        }
        return false;
    }

    private static Integer schemaVersion(Connection connection) throws SQLException {
        if (!SnapshotJdbc.tableExists(connection, "guild_schema_history")) {
            return null;
        }
        Statement statement = connection.createStatement();
        try {
            ResultSet rows = statement.executeQuery("SELECT MAX(schema_version) FROM guild_schema_history");
            try {
                if (!rows.next()) {
                    return null;
                }
                int value = rows.getInt(1);
                return rows.wasNull() ? null : Integer.valueOf(value);
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
    }

    // ----------------------------------------------------------------- preview

    /** Inspects the document against the target without writing anything. */
    public SnapshotPreview inspect(DataSource target, SnapshotDocument document) {
        if (document == null) {
            throw new NullPointerException("document");
        }
        try (Connection connection = target.getConnection()) {
            return inspect(connection, document);
        } catch (SQLException exception) {
            throw new SnapshotException("无法连接目标数据库: " + exception.getMessage(), exception);
        }
    }

    private SnapshotPreview inspect(Connection connection, SnapshotDocument document) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        String product = metadata.getDatabaseProductName();
        SnapshotDialect dialect = SnapshotDialect.fromProductName(product);
        List<String> conflicts = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();

        boolean schemaPresent = SnapshotJdbc.tableExists(connection, SnapshotTables.GUILDS)
                && columnExists(connection, SnapshotTables.GUILDS, "guild_id");
        if (!schemaPresent) {
            conflicts.add("目标库缺少 v4 公会结构（guilds.guild_id 不存在）。"
                    + "请先把存储配置指向该库并启动一次服务器以建立结构，或改用 SQLite 受控恢复库。");
        } else {
            Integer targetVersion = schemaVersion(connection);
            if (targetVersion == null) {
                warnings.add("目标库的 guild_schema_history 没有记录，无法确认结构版本。");
            } else if (targetVersion.intValue() != SnapshotFormat.SCHEMA_VERSION) {
                conflicts.add("目标库结构版本为 v" + targetVersion + "，快照需要 v"
                        + SnapshotFormat.SCHEMA_VERSION + "。");
            }
        }

        Map<String, Long> targetCounts = new LinkedHashMap<String, Long>();
        long targetTotal = 0L;
        for (SnapshotTable table : tables.asList()) {
            if (!SnapshotJdbc.tableExists(connection, table.getName())) {
                continue;
            }
            long count = SnapshotJdbc.count(connection, table.getName());
            targetCounts.put(table.getName(), Long.valueOf(count));
            targetTotal += count;
        }
        if (targetTotal > 0L) {
            StringBuilder detail = new StringBuilder();
            for (Map.Entry<String, Long> entry : targetCounts.entrySet()) {
                if (entry.getValue().longValue() <= 0L) {
                    continue;
                }
                if (detail.length() > 0) {
                    detail.append("，");
                }
                detail.append(entry.getKey()).append('=').append(entry.getValue());
            }
            conflicts.add("目标库不是空库（" + detail + "）。本功能只向空目标库导入；"
                    + "请改用新的空库或受控恢复库，导入成功后再手工切换。");
        }

        Map<String, Long> documentCounts = new LinkedHashMap<String, Long>();
        Map<String, Long> missingTables = new LinkedHashMap<String, Long>();
        for (SnapshotDocument.Table table : document.getTables()) {
            long rows = table.getRows().size();
            documentCounts.put(table.getName(), Long.valueOf(rows));
            boolean present = SnapshotJdbc.tableExists(connection, table.getName());
            if (!present) {
                if (!schemaPresent) {
                    // A target with no guild schema at all is reported once, above. Listing every
                    // missing table as its own conflict would bury the only actionable finding.
                    missingTables.put(table.getName(), Long.valueOf(rows));
                } else if (rows > 0L) {
                    conflicts.add("目标库缺少表 " + table.getName() + "，快照含 " + rows + " 行；"
                            + "请先让目标库创建该表（对应模块首次使用时会建表）。");
                } else {
                    missingTables.put(table.getName(), Long.valueOf(0L));
                    warnings.add("目标库缺少表 " + table.getName() + "，快照中该表没有数据，已跳过。");
                }
                continue;
            }
            if (schemaPresent) {
                checkColumns(connection, table, conflicts, warnings);
            }
        }

        return new SnapshotPreview(conflicts.isEmpty(), conflicts, warnings, product, dialect,
                schemaPresent, targetTotal == 0L, documentCounts, targetCounts, missingTables,
                document.getDigest(), document.getProductVersion(), document.getCreatedAt());
    }

    private void checkColumns(Connection connection, SnapshotDocument.Table table,
                              List<String> conflicts, List<String> warnings) throws SQLException {
        List<SnapshotJdbc.Column> targetColumns = SnapshotJdbc.columns(connection, table.getName());
        List<String> targetNames = new ArrayList<String>(targetColumns.size());
        for (SnapshotJdbc.Column column : targetColumns) {
            targetNames.add(column.getName());
        }
        for (String column : table.getColumns()) {
            if (!targetNames.contains(column)) {
                conflicts.add("目标库表 " + table.getName() + " 缺少快照中的列 " + column + "。");
            }
        }
        for (SnapshotJdbc.Column column : targetColumns) {
            if (targetNames.contains(column.getName()) && table.getColumns().contains(column.getName())) {
                continue;
            }
            if (!column.isNullable() && !column.isAutoIncrement()) {
                conflicts.add("目标库表 " + table.getName() + " 的列 " + column.getName()
                        + " 不允许为空且不在快照中，导入会失败。");
            } else if (!column.isAutoIncrement()) {
                warnings.add("目标库表 " + table.getName() + " 的列 " + column.getName()
                        + " 不在快照中，将使用数据库默认值。");
            }
        }
        for (String redacted : table.getRedacted()) {
            warnings.add("表 " + table.getName() + " 的列 " + redacted + " 在导出时已脱敏，导入后为空值。");
        }
    }

    // -------------------------------------------------------------------- load

    /**
     * Loads the document into an empty target inside one transaction.
     *
     * @throws SnapshotException when the target is not loadable or any step fails; the
     *                           target is then unchanged
     */
    public SnapshotImportResult load(DataSource target, SnapshotDocument document) {
        if (document == null) {
            throw new NullPointerException("document");
        }
        try (Connection connection = target.getConnection()) {
            return load(connection, document);
        } catch (SQLException exception) {
            throw new SnapshotException("导入快照时数据库出错: " + exception.getMessage(), exception);
        }
    }

    private SnapshotImportResult load(Connection connection, SnapshotDocument document) throws SQLException {
        SnapshotDialect dialect = SnapshotDialect.fromProductName(connection.getMetaData().getDatabaseProductName());
        List<String> warnings = new ArrayList<String>();
        List<String> realigned = new ArrayList<String>();
        Map<String, Long> loaded = new LinkedHashMap<String, Long>();

        connection.setAutoCommit(false);
        boolean committed = false;
        try {
            requireEmptyTarget(connection);
            deferForeignKeys(connection, dialect);

            for (SnapshotTable registered : tables.asList()) {
                SnapshotDocument.Table table = document.table(registered.getName());
                if (table == null || table.getRows().size() == 0) {
                    continue;
                }
                if (!SnapshotJdbc.tableExists(connection, table.getName())) {
                    throw new SnapshotException("目标库缺少表 " + table.getName() + "，已取消导入。");
                }
                insertRows(connection, registered, table, warnings);
                loaded.put(table.getName(), Long.valueOf(table.getRows().size()));
            }

            verifyCounts(connection, loaded);
            verifyReferences(connection, document, warnings);
            realigned.addAll(realignIdentities(connection, dialect, loaded, warnings, true));
            connection.commit();
            committed = true;
        } catch (SQLException exception) {
            rollback(connection, exception);
            throw new SnapshotException("导入快照失败，已回滚，目标库未改变: " + exception.getMessage(), exception);
        } catch (SnapshotException exception) {
            rollback(connection, exception);
            throw exception;
        } catch (RuntimeException exception) {
            rollback(connection, exception);
            throw new SnapshotException("导入快照失败，已回滚，目标库未改变: " + exception.getMessage(), exception);
        } finally {
            if (committed) {
                restoreForeignKeys(connection, dialect);
            }
        }
        connection.setAutoCommit(true);
        // MySQL cannot realign inside the transaction, so the remaining identities are
        // handled once the data is durable.
        realigned.addAll(realignIdentities(connection, dialect, loaded, warnings, false));
        return new SnapshotImportResult(loaded, warnings, realigned, dialect, document.getDigest());
    }

    private void requireEmptyTarget(Connection connection) throws SQLException {
        List<String> occupied = new ArrayList<String>();
        for (SnapshotTable table : tables.asList()) {
            if (!SnapshotJdbc.tableExists(connection, table.getName())) {
                continue;
            }
            long count = SnapshotJdbc.count(connection, table.getName());
            if (count > 0L) {
                occupied.add(table.getName() + "=" + count);
            }
        }
        if (!occupied.isEmpty()) {
            throw new SnapshotException("目标库在导入期间出现了数据（" + occupied
                    + "），已取消导入。本功能只向空目标库导入。");
        }
    }

    /**
     * Relaxes foreign-key enforcement for the duration of the load.
     *
     * <p>Rows are inserted parents-first, so this is belt and braces; it keeps the load
     * valid for any future table whose parent is not registered, and every relationship is
     * verified explicitly before the commit.
     */
    private static void deferForeignKeys(Connection connection, SnapshotDialect dialect) {
        Statement statement = null;
        try {
            statement = connection.createStatement();
            switch (dialect) {
                case SQLITE:
                    statement.execute("PRAGMA defer_foreign_keys = ON");
                    break;
                case MYSQL:
                case MARIADB:
                    statement.execute("SET FOREIGN_KEY_CHECKS = 0");
                    break;
                case POSTGRESQL:
                    statement.execute("SET CONSTRAINTS ALL DEFERRED");
                    break;
                default:
                    break;
            }
        } catch (SQLException ignored) {
            // The explicit verification below is the real guarantee; ordering covers the rest.
        } finally {
            closeQuietly(statement);
        }
    }

    private static void restoreForeignKeys(Connection connection, SnapshotDialect dialect) {
        if (dialect != SnapshotDialect.MYSQL && dialect != SnapshotDialect.MARIADB) {
            return;
        }
        Statement statement = null;
        try {
            statement = connection.createStatement();
            statement.execute("SET FOREIGN_KEY_CHECKS = 1");
        } catch (SQLException ignored) {
            // The setting is session scoped and the connection is closed right after.
        } finally {
            closeQuietly(statement);
        }
    }

    private void insertRows(Connection connection, SnapshotTable registered, SnapshotDocument.Table table,
                            List<String> warnings) throws SQLException {
        List<SnapshotJdbc.Column> targetColumns = SnapshotJdbc.columns(connection, table.getName());
        Map<String, SnapshotJdbc.Column> byName = new LinkedHashMap<String, SnapshotJdbc.Column>();
        for (SnapshotJdbc.Column column : targetColumns) {
            byName.put(column.getName(), column);
        }
        List<SnapshotJdbc.Column> bound = new ArrayList<SnapshotJdbc.Column>(table.getColumns().size());
        for (String column : table.getColumns()) {
            SnapshotJdbc.Column target = byName.get(column);
            if (target == null) {
                throw new SnapshotException("目标库表 " + table.getName() + " 缺少列 " + column + "，已取消导入。");
            }
            bound.add(target);
        }
        Map<String, ImportColumnRule> rules = applicableRules(registered, table);
        Map<String, Integer> remapped = new LinkedHashMap<String, Integer>();

        String sql = insertSql(table);
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            int pending = 0;
            for (Map<String, Object> row : table.getRows()) {
                for (int index = 0; index < bound.size(); index++) {
                    String column = table.getColumns().get(index);
                    Object value = row.get(column);
                    ImportColumnRule rule = rules.get(column);
                    if (rule != null && value instanceof String) {
                        String original = (String) value;
                        String adjusted = rule.apply(original);
                        if (adjusted != null && !adjusted.equals(original)) {
                            value = adjusted;
                            Integer seen = remapped.get(column);
                            remapped.put(column, Integer.valueOf(seen == null ? 1 : seen.intValue() + 1));
                        }
                    }
                    bind(statement, index + 1, value, bound.get(index), table.getName());
                }
                statement.addBatch();
                pending++;
                if (pending >= BATCH_SIZE) {
                    statement.executeBatch();
                    pending = 0;
                }
            }
            if (pending > 0) {
                statement.executeBatch();
            }
        } finally {
            statement.close();
        }
        for (Map.Entry<String, Integer> entry : remapped.entrySet()) {
            warnings.add("表 " + table.getName() + " 的列 " + entry.getKey() + " 有 " + entry.getValue()
                    + " 行在导入时被改为对账状态，需要管理员人工核对；快照中的外部动作不会被重放。");
        }
    }

    /** Rules whose column actually exists in this table; a rule for an absent column is ignored. */
    private static Map<String, ImportColumnRule> applicableRules(SnapshotTable registered,
                                                                 SnapshotDocument.Table table) {
        Map<String, ImportColumnRule> rules = new LinkedHashMap<String, ImportColumnRule>();
        for (ImportColumnRule rule : registered.getImportRules()) {
            if (table.getColumns().contains(rule.getColumn())) {
                rules.put(rule.getColumn(), rule);
            }
        }
        return rules;
    }

    private static String insertSql(SnapshotDocument.Table table) {
        SnapshotJdbc.requireIdentifier(table.getName(), "table");
        StringBuilder sql = new StringBuilder("INSERT INTO ").append(table.getName()).append(" (");
        for (int index = 0; index < table.getColumns().size(); index++) {
            SnapshotJdbc.requireIdentifier(table.getColumns().get(index), "column");
            if (index > 0) {
                sql.append(',');
            }
            sql.append(table.getColumns().get(index));
        }
        sql.append(") VALUES (");
        for (int index = 0; index < table.getColumns().size(); index++) {
            if (index > 0) {
                sql.append(',');
            }
            sql.append('?');
        }
        return sql.append(')').toString();
    }

    /** Binds one snapshot value to a target column, converting only between compatible kinds. */
    private static void bind(PreparedStatement statement, int index, Object value,
                             SnapshotJdbc.Column column, String table) throws SQLException {
        if (value == null) {
            statement.setNull(index, column.getJdbcType());
            return;
        }
        switch (column.getJdbcType()) {
            case Types.BOOLEAN:
            case Types.BIT:
                statement.setBoolean(index, asBoolean(value, table, column));
                return;
            case Types.TINYINT:
            case Types.SMALLINT:
            case Types.INTEGER:
            case Types.BIGINT:
                statement.setLong(index, asLong(value, table, column));
                return;
            default:
                statement.setString(index, asText(value));
        }
    }

    private static boolean asBoolean(Object value, String table, SnapshotJdbc.Column column) {
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        if (value instanceof Long) {
            return ((Long) value).longValue() != 0L;
        }
        String text = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
            return false;
        }
        throw new SnapshotException("表 " + table + " 的列 " + column.getName() + " 需要布尔值，快照中为 " + text + "。");
    }

    private static long asLong(Object value, String table, SnapshotJdbc.Column column) {
        if (value instanceof Long) {
            return ((Long) value).longValue();
        }
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue() ? 1L : 0L;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException exception) {
            throw new SnapshotException("表 " + table + " 的列 " + column.getName()
                    + " 需要整数，快照中为 " + value + "。", exception);
        }
    }

    private static String asText(Object value) {
        return String.valueOf(value);
    }

    private void verifyCounts(Connection connection, Map<String, Long> loaded) throws SQLException {
        List<String> mismatched = new ArrayList<String>();
        for (Map.Entry<String, Long> entry : loaded.entrySet()) {
            long actual = SnapshotJdbc.count(connection, entry.getKey());
            if (actual != entry.getValue().longValue()) {
                mismatched.add(entry.getKey() + " 期望 " + entry.getValue() + " 实际 " + actual);
            }
        }
        if (!mismatched.isEmpty()) {
            throw new SnapshotException("导入后行数不一致，已取消导入: " + mismatched);
        }
    }

    /**
     * Verifies declared foreign keys plus the guild/member invariants the schema cannot express.
     *
     * <p>The check is driven by the snapshot's own table set rather than by the rows that
     * happened to be inserted, so an empty child table cannot hide a broken parent.
     */
    private void verifyReferences(Connection connection, SnapshotDocument document, List<String> warnings)
            throws SQLException {
        for (SnapshotDocument.Table table : document.getTables()) {
            if (!SnapshotJdbc.tableExists(connection, table.getName())) {
                continue;
            }
            for (SnapshotJdbc.ForeignKey key : SnapshotJdbc.importedKeys(connection, table.getName())) {
                if (!SnapshotJdbc.tableExists(connection, key.getParentTable())) {
                    continue;
                }
                long orphans = countOrphans(connection, table.getName(), key);
                if (orphans > 0L) {
                    throw new SnapshotException("导入后发现 " + orphans + " 行 " + table.getName() + "."
                            + key.getChildColumn() + " 找不到 " + key.getParentTable() + "."
                            + key.getParentColumn() + "，已取消导入。");
                }
            }
        }
        boolean hasGuilds = document.table(SnapshotTables.GUILDS) != null;
        boolean hasMembers = document.table(SnapshotTables.GUILD_MEMBERS) != null;
        if (hasGuilds && hasMembers) {
            long owners = count(connection,
                    "SELECT COUNT(*) FROM guilds g LEFT JOIN guild_members m ON m.guild_id=g.guild_id "
                            + "AND m.player_uuid=g.guild_owner AND m.role='OWNER' WHERE m.player_uuid IS NULL");
            if (owners > 0L) {
                throw new SnapshotException("导入后有 " + owners + " 个公会的会长不是 OWNER 成员，已取消导入。");
            }
        }
        if (hasGuilds) {
            long duplicates = count(connection,
                    "SELECT COUNT(*) FROM (SELECT guild_name_normalized FROM guilds GROUP BY guild_name_normalized "
                            + "HAVING COUNT(*) > 1) duplicate_names");
            if (duplicates > 0L) {
                throw new SnapshotException("导入后存在重复的公会规范化名称，已取消导入。");
            }
            long negative = count(connection, "SELECT COUNT(*) FROM guilds WHERE experience < 0 OR daily_experience < 0");
            if (negative > 0L) {
                throw new SnapshotException("导入后存在负数公会经验，已取消导入。");
            }
        }
        if (document.table(SnapshotTables.GUILD_BANKS) != null) {
            long negative = count(connection, "SELECT COUNT(*) FROM guild_banks WHERE balance < 0");
            if (negative > 0L) {
                throw new SnapshotException("导入后存在负数公会银行余额，已取消导入。");
            }
        }
        if (hasMembers) {
            long duplicateMembers = count(connection,
                    "SELECT COUNT(*) FROM (SELECT player_uuid FROM guild_members GROUP BY player_uuid "
                            + "HAVING COUNT(*) > 1) duplicate_members");
            if (duplicateMembers > 0L) {
                throw new SnapshotException("导入后有玩家同时属于多个公会，已取消导入。");
            }
        }
        for (SnapshotDocument.Table table : document.getTables()) {
            if (table.getName().endsWith("_legacy") && table.getRows().size() > 0) {
                warnings.add("快照包含历史表 " + table.getName() + "，请确认它是否仍需要。");
            }
        }
    }

    private static long countOrphans(Connection connection, String table, SnapshotJdbc.ForeignKey key)
            throws SQLException {
        SnapshotJdbc.requireIdentifier(table, "table");
        SnapshotJdbc.requireIdentifier(key.getParentTable(), "referenced table");
        SnapshotJdbc.requireIdentifier(key.getChildColumn(), "foreign key column");
        SnapshotJdbc.requireIdentifier(key.getParentColumn(), "referenced column");
        return count(connection, "SELECT COUNT(*) FROM " + table + " c WHERE c." + key.getChildColumn()
                + " IS NOT NULL AND NOT EXISTS (SELECT 1 FROM " + key.getParentTable() + " p WHERE p."
                + key.getParentColumn() + " = c." + key.getChildColumn() + ")");
    }

    private static long count(Connection connection, String sql) throws SQLException {
        Statement statement = connection.createStatement();
        try {
            ResultSet rows = statement.executeQuery(sql);
            try {
                return rows.next() ? rows.getLong(1) : 0L;
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
    }

    // --------------------------------------------------------------- identities

    /**
     * Moves auto-increment counters past the identifiers that were loaded.
     *
     * <p>Inside the transaction only statements that are safe there are used: SQLite's
     * {@code sqlite_sequence} update and PostgreSQL's {@code setval}. MySQL's
     * {@code ALTER TABLE ... AUTO_INCREMENT} implicitly commits, so it runs after the
     * commit; it is also unnecessary there, because inserting an explicit value already
     * advances the counter.
     */
    private List<String> realignIdentities(Connection connection, SnapshotDialect dialect,
                                           Map<String, Long> loaded, List<String> warnings,
                                           boolean insideTransaction) {
        List<String> applied = new ArrayList<String>();
        if (!dialect.supportsIdentityRealignment()) {
            return applied;
        }
        boolean mysqlFamily = dialect == SnapshotDialect.MYSQL || dialect == SnapshotDialect.MARIADB;
        if (mysqlFamily == insideTransaction) {
            return applied;
        }
        for (String table : loaded.keySet()) {
            try {
                for (SnapshotJdbc.Column column : SnapshotJdbc.columns(connection, table)) {
                    if (!column.isAutoIncrement()) {
                        continue;
                    }
                    long highest = highestValue(connection, table, column.getName());
                    if (highest <= 0L) {
                        continue;
                    }
                    boolean changed;
                    switch (dialect) {
                        case SQLITE:
                            changed = realignSqlite(connection, table, highest);
                            break;
                        case POSTGRESQL:
                            changed = realignPostgres(connection, table, column.getName(), highest);
                            break;
                        default:
                            changed = realignMySql(connection, table, highest);
                            break;
                    }
                    if (changed) {
                        applied.add(table + "." + column.getName() + " -> " + (highest + 1L));
                    }
                }
            } catch (SQLException exception) {
                warnings.add("无法为表 " + table + " 重建自增序列，请手工核对: " + exception.getMessage());
            }
        }
        return applied;
    }

    private static long highestValue(Connection connection, String table, String column) throws SQLException {
        SnapshotJdbc.requireIdentifier(table, "table");
        SnapshotJdbc.requireIdentifier(column, "column");
        Statement statement = connection.createStatement();
        try {
            ResultSet rows = statement.executeQuery("SELECT MAX(" + column + ") FROM " + table);
            try {
                if (!rows.next()) {
                    return 0L;
                }
                long value = rows.getLong(1);
                return rows.wasNull() ? 0L : value;
            } finally {
                rows.close();
            }
        } finally {
            statement.close();
        }
    }

    private static boolean realignSqlite(Connection connection, String table, long highest) throws SQLException {
        if (!SnapshotJdbc.tableExists(connection, "sqlite_sequence")) {
            return false;
        }
        PreparedStatement update = connection.prepareStatement(
                "UPDATE sqlite_sequence SET seq=? WHERE name=? AND seq<?");
        try {
            update.setLong(1, highest);
            update.setString(2, table);
            update.setLong(3, highest);
            return update.executeUpdate() > 0;
        } finally {
            update.close();
        }
    }

    private static boolean realignPostgres(Connection connection, String table, String column, long highest)
            throws SQLException {
        String sequence = null;
        PreparedStatement lookup = connection.prepareStatement("SELECT pg_get_serial_sequence(?,?)");
        try {
            lookup.setString(1, table);
            lookup.setString(2, column);
            ResultSet rows = lookup.executeQuery();
            try {
                if (rows.next()) {
                    sequence = rows.getString(1);
                }
            } finally {
                rows.close();
            }
        } finally {
            lookup.close();
        }
        if (sequence == null) {
            SnapshotJdbc.requireIdentifier(table, "table");
            SnapshotJdbc.requireIdentifier(column, "column");
            Statement alter = connection.createStatement();
            try {
                alter.execute("ALTER TABLE " + table + " ALTER COLUMN " + column + " RESTART WITH " + (highest + 1L));
                return true;
            } finally {
                alter.close();
            }
        }
        PreparedStatement setval = connection.prepareStatement("SELECT setval(?,?,true)");
        try {
            setval.setString(1, sequence);
            setval.setLong(2, highest);
            setval.execute();
            return true;
        } finally {
            setval.close();
        }
    }

    private static boolean realignMySql(Connection connection, String table, long highest) throws SQLException {
        SnapshotJdbc.requireIdentifier(table, "table");
        Statement statement = connection.createStatement();
        try {
            statement.execute("ALTER TABLE " + table + " AUTO_INCREMENT = " + (highest + 1L));
            return true;
        } finally {
            statement.close();
        }
    }

    private static void rollback(Connection connection, Exception cause) {
        try {
            connection.rollback();
        } catch (SQLException exception) {
            cause.addSuppressed(exception);
        }
        try {
            connection.setAutoCommit(true);
        } catch (SQLException ignored) {
            // Closing the connection releases the transaction either way.
        }
    }

    private static void closeQuietly(Statement statement) {
        if (statement == null) {
            return;
        }
        try {
            statement.close();
        } catch (SQLException ignored) {
            // Nothing actionable at this point.
        }
    }
}

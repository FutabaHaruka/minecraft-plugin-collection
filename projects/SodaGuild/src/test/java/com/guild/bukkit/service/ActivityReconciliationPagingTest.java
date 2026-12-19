package com.guild.bukkit.service;

import com.guild.bukkit.gui.admin.GuildAdminGateway;
import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;
import com.guild.persistence.ActivitySchema;
import com.guild.persistence.DatabaseDialect;
import com.guild.persistence.GuildActivityRepository;
import com.guild.persistence.JdbcAdminStore;
import com.guild.persistence.SchemaExtension;
import com.guild.persistence.StorageConfig;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Real-SQLite regression for the admin reconciliation page.
 *
 * <p>More than {@code 1000} non-success rows are seeded so the old per-state scan cap would
 * under-report and truncate the page. The page must come from an exact {@code COUNT} plus one
 * bounded {@code LIMIT OFFSET}, keep all four non-success states, order by
 * {@code updated_at DESC, item_id DESC} and survive a page number whose product with the page
 * size overflows an {@code int}.</p>
 */
public final class ActivityReconciliationPagingTest {
    private static final Logger QUIET = Logger.getLogger("SodaGuildReconciliationPagingTest");
    private static final UUID OWNER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final long GUILD_ID = 1L;
    private static final LocalDate DAY = LocalDate.of(2024, 1, 15);

    private Path database;
    private JdbcGuildRepositoryAdapter repository;
    private BukkitGuildService service;
    private AsyncGuildOperations operations;
    private GuildActivityRepository activityRepository;
    private GuildAdminOperations admin;

    @Before
    public void setUp() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("soda-reconcile").toFile();
        dir.deleteOnExit();
        database = dir.toPath().resolve("guilds.db");
        repository = new JdbcGuildRepositoryAdapter(StorageConfig.sqlite(database), true, null,
                Collections.singletonList(ACTIVITY_EXTENSION));
        service = new BukkitGuildService(repository, () -> true);
        Thread primary = Thread.currentThread();
        operations = new AsyncGuildOperations(service, repository, GuildValidationPolicy.coreLimits(),
                () -> Thread.currentThread() == primary, () -> true, task -> task.run(),
                (task, delay) -> task.run(), QUIET);
        CompletableFuture<List<Guild>> loaded = operations.openAndLoad();
        service.startWithLoaded(await(loaded));
        activityRepository = new GuildActivityRepository(repository.getDataSource());
        admin = new GuildAdminOperations(service, operations, new JdbcAdminStore(repository.getDataSource()),
                GuildValidationPolicy.coreLimits(), 100, QUIET).withActivityLedger(activityRepository);
        seedGuildAndRows();
    }

    @After
    public void tearDown() throws Exception {
        if (operations != null) {
            await(operations.shutdown());
            operations = null;
        }
        if (repository != null) {
            repository.close();
            repository = null;
        }
    }

    /**
     * Seeds 1,100 PENDING rows (more than the old per-state scan cap of 1000 on its own), 100 more
     * rows spread over IN_PROGRESS / FAILED / UNCERTAIN, and 40 SUCCEEDED rows. Many rows share
     * an updated_at so the item_id tie-break is exercised too.
     */
    private void seedGuildAndRows() throws Exception {
        Guild prepared = new Guild(new GuildId(0L), new GuildName("Alpha"), OWNER);
        Guild stored = await(operations.storageTask(() -> repository.create(prepared)));
        assertEquals(GUILD_ID, stored.getId().value());

        try (Connection connection = repository.getDataSource().getConnection()) {
            ActivitySchema.create(connection, DatabaseDialect.SQLITE);
            connection.setAutoCommit(false);
            String insert = "INSERT INTO " + ActivitySchema.TABLE_REWARD_ITEMS
                    + " (settlement_id,item_index,reward_type,player_uuid,guild_id,activity_date,tier_index,amount,"
                    + "reward_id,record_id,state,attempts,detail,created_at,updated_at,policy_signature)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
            try (PreparedStatement statement = connection.prepareStatement(insert)) {
                int index = 0;
                for (; index < 1100; index++) {
                    long updatedAt = 5_000L + (index % 300); // many rows share an updated_at
                    bindItem(statement, 1L, index, "MONEY", 1000L + index, "pending-" + index, "PENDING", 0,
                            "seeded PENDING", updatedAt, "sig-" + index);
                    statement.addBatch();
                }
                String[] others = { "IN_PROGRESS", "FAILED", "UNCERTAIN" };
                for (int extra = 0; extra < 100; extra++, index++) {
                    String state = others[extra % others.length];
                    long updatedAt = 5_000L + (index % 300);
                    bindItem(statement, 1L, index, "MONEY", 1000L + index, "other-" + index, state, 0,
                            "seeded " + state, updatedAt, "sig-" + index);
                    statement.addBatch();
                }
                for (int success = 0; success < 40; success++, index++) {
                    bindItem(statement, 1L, index, "MONEY", 9000L + success, "success-" + success, "SUCCEEDED",
                            0, "done", 9_000L + success, "sig-s" + success);
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            connection.commit();
            connection.setAutoCommit(true);
        }
    }

    private static void bindItem(PreparedStatement statement, long settlementId, int itemIndex, String type,
                                 long amount, String rewardId, String state, int attempts, String detail,
                                 long updatedAt, String signature) throws SQLException {
        statement.setLong(1, settlementId);
        statement.setInt(2, itemIndex);
        statement.setString(3, type);
        statement.setString(4, OWNER.toString());
        statement.setLong(5, GUILD_ID);
        statement.setString(6, DAY.toString());
        statement.setInt(7, 1);
        statement.setLong(8, amount);
        statement.setString(9, rewardId);
        statement.setString(10, OWNER + "|" + DAY + "|1|" + rewardId);
        statement.setString(11, state);
        statement.setInt(12, attempts);
        statement.setString(13, detail);
        statement.setLong(14, updatedAt);
        statement.setLong(15, updatedAt);
        statement.setString(16, signature);
    }

    @Test
    public void pageCountsAllFourStatesExactlyAndReadsPastTheOldScanCap() throws Exception {
        // PENDING alone has 1,100 rows: the old per-state scan cap of 1000 would lose 100 of them.
        GuildAdminGateway.ReconciliationPage first = await(admin.reconciliation(0, 50));
        assertEquals("exact DB count over the four non-success states", 1200, first.getTotal());
        assertEquals(50, first.getEntries().size());
        assertEquals(0, first.getPage());
        assertEquals(50, first.getPageSize());

        // Walk every page and confirm all 1200 non-success rows are reachable, no duplicates.
        List<String> seen = new ArrayList<String>();
        for (int page = 0; page < 24; page++) {
            GuildAdminGateway.ReconciliationPage current = await(admin.reconciliation(page, 50));
            assertEquals(1200, current.getTotal());
            for (GuildAdminGateway.ReconciliationEntry entry : current.getEntries()) {
                seen.add(entry.getPlayerId() + "|" + entry.getDate() + "|" + entry.getTier() + "|"
                        + entry.getAmount() + "|" + entry.getState());
            }
        }
        assertEquals(1200, seen.size());
        assertEquals(1200, new HashSet<String>(seen).size());
        for (String unique : seen) {
            assertTrue("terminal success must be excluded: " + unique, !unique.endsWith("SUCCEEDED"));
        }
    }

    @Test
    public void aSingleStateWithMoreThanOneThousandRowsIsFullyReachable() throws Exception {
        // Every PENDING row is reachable exactly once across its pages, proving the 1000-row
        // per-state scan cap no longer truncates the state.
        Set<String> pending = new HashSet<String>();
        int pages = 0;
        for (int page = 0; ; page++) {
            GuildAdminGateway.ReconciliationPage current = await(admin.reconciliation(page, 50));
            if (current.getEntries().isEmpty()) {
                break;
            }
            pages++;
            for (GuildAdminGateway.ReconciliationEntry entry : current.getEntries()) {
                if ("PENDING".equals(entry.getState())) {
                    pending.add(entry.getDate() + "|" + entry.getTier() + "|" + entry.getAmount()
                            + "|" + entry.getState());
                }
            }
            assertTrue("the page walk must terminate", pages < 100);
        }
        assertEquals(1100, pending.size());
        assertTrue("at least 22 pages are needed for 1,100 PENDING rows alone", pages >= 22);
    }

    @Test
    public void pageIncludesEveryOneOfTheFourNonSuccessStates() throws Exception {
        GuildAdminGateway.ReconciliationPage page = await(admin.reconciliation(0, 50));
        HashSet<String> states = new HashSet<String>();
        for (GuildAdminGateway.ReconciliationEntry entry : page.getEntries()) {
            states.add(entry.getState());
        }
        for (String expected : Arrays.asList("PENDING", "IN_PROGRESS", "FAILED", "UNCERTAIN")) {
            assertTrue("page must expose " + expected + " but saw " + states, states.contains(expected));
        }
    }

    @Test
    public void orderIsUpdatedAtDescendingThenItemIdDescending() throws Exception {
        GuildAdminGateway.ReconciliationPage page = await(admin.reconciliation(0, 50));
        List<Long> itemIds = new ArrayList<Long>();
        for (GuildAdminGateway.ReconciliationEntry entry : page.getEntries()) {
            itemIds.add(Long.valueOf(entry.getAmount())); // amount encodes the seeded item ordinal
        }
        // The newest updated_at is 5_299; all rows with it must come first, item_id DESC.
        long maxUpdatedAt = 5_299L;
        List<Long> expected = seededItemIdsInOrder(maxUpdatedAt, 50);
        assertEquals(expected, itemIds);
    }

    private List<Long> seededItemIdsInOrder(long updatedAt, int limit) throws SQLException {
        List<Long> result = new ArrayList<Long>();
        try (Connection connection = repository.getDataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT item_id FROM "
                     + ActivitySchema.TABLE_REWARD_ITEMS + " WHERE state IN ('PENDING','IN_PROGRESS','FAILED','UNCERTAIN')"
                     + " ORDER BY updated_at DESC,item_id DESC LIMIT ?")) {
            statement.setInt(1, limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    long itemId = rows.getLong(1);
                    // amount = 1000 + (item_id - 1)
                    result.add(Long.valueOf(1000L + (itemId - 1L)));
                }
            }
        }
        return result;
    }

    @Test
    public void largePageNumberOverflowYieldsAnEmptyPageNotAFailure() throws Exception {
        GuildAdminGateway.ReconciliationPage huge = await(admin.reconciliation(Integer.MAX_VALUE, 50));
        assertEquals(1200, huge.getTotal());
        assertTrue("a page beyond the end is empty", huge.getEntries().isEmpty());
        assertEquals(Integer.MAX_VALUE, huge.getPage());

        GuildAdminGateway.ReconciliationPage pastEnd = await(admin.reconciliation(1000, 50));
        assertEquals(1200, pastEnd.getTotal());
        assertTrue(pastEnd.getEntries().isEmpty());

        GuildAdminGateway.ReconciliationPage last = await(admin.reconciliation(23, 50));
        assertEquals(1200, last.getTotal());
        assertEquals(50, last.getEntries().size());
    }

    private static final SchemaExtension ACTIVITY_EXTENSION = new SchemaExtension() {
        @Override public String name() { return ActivitySchema.NAME; }

        @Override public void create(Connection connection, DatabaseDialect dialect) throws SQLException {
            ActivitySchema.create(connection, dialect);
        }

        @Override public List<String> tables() { return Arrays.asList(ActivitySchema.TABLES); }
    };

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        try {
            return future.get(30L, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw failure;
        }
    }
}

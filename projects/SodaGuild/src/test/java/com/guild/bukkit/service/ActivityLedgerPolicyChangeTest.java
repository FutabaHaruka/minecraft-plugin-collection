package com.guild.bukkit.service;

import com.guild.bukkit.activity.ActivityExternalActions;
import com.guild.bukkit.activity.ActivityGuildLookup;
import com.guild.bukkit.activity.ActivityLedgerPort;
import com.guild.bukkit.activity.ActivityNotifier;
import com.guild.bukkit.activity.ActivityRewardDispatcher;
import com.guild.bukkit.activity.ActivityRuntime;
import com.guild.bukkit.activity.ActivityScheduler;
import com.guild.bukkit.activity.ActivitySettings;
import com.guild.bukkit.activity.JdbcActivityLedgerPort;
import com.guild.bukkit.activity.TimeSource;
import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;
import com.guild.persistence.ActivityProgress;
import com.guild.persistence.ActivityRewardItem;
import com.guild.persistence.ActivityRewardSpec;
import com.guild.persistence.ActivityRewardState;
import com.guild.persistence.ActivityRewardType;
import com.guild.persistence.ActivitySchema;
import com.guild.persistence.ActivitySettlementRequest;
import com.guild.persistence.ActivitySettlementResult;
import com.guild.persistence.DatabaseDialect;
import com.guild.persistence.GuildActivityRepository;
import com.guild.persistence.SchemaExtension;
import com.guild.persistence.StorageConfig;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Real-SQLite regression for the pending-item policy gate.
 *
 * <p>The ledger stores each pending row with the type, amount and policy fingerprint approved at
 * settlement time. When the configured reward is later deleted or edited (amount, type or command
 * template), the row must not be executed under the new policy and must not stay PENDING blocking
 * later rows: {@code loadPending} parks it in the existing {@code UNCERTAIN} state with an
 * explicit reason by a CAS on the original record id, fingerprint and PENDING state.</p>
 *
 * <p>Lives in this package because the {@link AsyncGuildOperations} test constructor is package
 * visible on purpose.</p>
 */
public final class ActivityLedgerPolicyChangeTest {
    private static final Logger QUIET = Logger.getLogger("SodaGuildPolicyChangeTest");
    private static final UUID PLAYER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID OPERATOR = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final long GUILD_ID = 1L;
    private static final LocalDate DAY = LocalDate.of(2024, 1, 15);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private final Thread primary = Thread.currentThread();
    private final LinkedBlockingQueue<Runnable> primaryQueue = new LinkedBlockingQueue<Runnable>();
    private final Executor primaryExecutor = task -> primaryQueue.add(task);
    private final RecordingActions actions = new RecordingActions();
    private final Set<UUID> online = new LinkedHashSet<UUID>();

    private Path database;
    private JdbcGuildRepositoryAdapter repository;
    private BukkitGuildService service;
    private AsyncGuildOperations operations;
    private GuildActivityRepository activityRepository;
    private ActivitySettings settings;
    private JdbcActivityLedgerPort ledger;
    private int callbacksRun;

    @Before
    public void setUp() throws Exception {
        database = folder.newFolder("data").toPath().resolve("guilds.db");
        settings = settings(money(100L));
        repository = new JdbcGuildRepositoryAdapter(StorageConfig.sqlite(database), true, null,
                Collections.singletonList(ACTIVITY_EXTENSION));
        service = new BukkitGuildService(repository, () -> Thread.currentThread() == primary);
        operations = new AsyncGuildOperations(service, repository, GuildValidationPolicy.coreLimits(),
                () -> Thread.currentThread() == primary, () -> true, primaryQueue::add,
                (task, delay) -> primaryQueue.add(task), QUIET);
        CompletableFuture<List<Guild>> loaded = operations.openAndLoad();
        drain();
        service.startWithLoaded(await(loaded));
        activityRepository = new GuildActivityRepository(repository.getDataSource());
        ledger = new JdbcActivityLedgerPort(repository.getDataSource(), operations, () -> settings);
        assertTrue(await(ledger.initialize()));
        createGuild();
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

    private void createGuild() throws Exception {
        Guild prepared = new Guild(new GuildId(0L), new GuildName("Alpha"), PLAYER);
        Guild stored = await(operations.storageTask(() -> repository.create(prepared)));
        assertEquals(GUILD_ID, stored.getId().value());
    }

    // ------------------------------------------------------------------ tests

    @Test
    public void disabledModuleLeavesPendingRowsUntouched() throws Exception {
        ActivityRewardItem item = settleMoneyReward("money");
        ActivityLedgerPort.PendingReward pending = await(ledger.loadPending(PLAYER, DAY)).get(0);
        settings = ActivitySettings.disabled();
        assertTrue(await(ledger.loadPending(PLAYER, DAY)).isEmpty());
        assertFalse(await(ledger.claim(pending)));
        assertEquals(ActivityRewardState.PENDING, itemOf(item.getRecordId()).getState());
        settings = settings(money(100L));
        assertEquals(1, await(ledger.loadPending(PLAYER, DAY)).size());
    }

    @Test
    public void inconsistentStoredAmountIsNotReplayedEvenWhenTheFingerprintMatches() throws Exception {
        ActivityRewardItem item = ingest(1, "money", ActivityRewardType.MONEY, 101L, signature(money(100L)));
        assertTrue(await(ledger.loadPending(PLAYER, DAY)).isEmpty());
        assertEquals(ActivityRewardState.UNCERTAIN, itemOf(item.getRecordId()).getState());
    }

    @Test
    public void editedAmountParksThePendingRowWithItsOriginalFingerprint() throws Exception {
        ActivityRewardItem item = settleMoneyReward("money");
        settings = settings(money(999L));

        // The pending row no longer matches the configured amount: it must not be replayed.
        assertTrue(await(ledger.loadPending(PLAYER, DAY)).isEmpty());

        ActivityRewardItem parked = itemOf(item.getRecordId());
        assertEquals("mismatched row is parked in the existing reconciliation state",
                ActivityRewardState.UNCERTAIN, parked.getState());
        assertEquals("original approved policy fingerprint is preserved", item.getPolicySignature(),
                parked.getPolicySignature());
        assertNotNull(parked.getDetail());
        assertTrue(parked.getDetail().contains("策略已变更"));
        assertFalse("a parked row can never be claimed", await(ledger.claim(parked.getRecordId())));
        assertTrue("a parked row is no longer pending", await(ledger.loadPending(PLAYER, DAY)).isEmpty());
        assertTrue("nothing was executed under the new amount", actions.deposits.isEmpty());
    }

    @Test
    public void deletedRewardParksTheRowAndDoesNotBlockLaterPendingRows() throws Exception {
        ActivityRewardItem old = settleMoneyReward("money");
        // The reward is removed from the configuration entirely; the next tier now settles a
        // different reward that must still be dispatched.
        settings = settings(consoleCommand("say hi"));
        ActivitySettlementResult second = activityRepository.settle(ActivitySettlementRequest.builder(
                        PLAYER, DAY, 2, GUILD_ID).intervalMillis(60000L).accumulatedMillis(120000L)
                .dailyTierLimit(4)
                .reward(new ActivityRewardSpec(ActivityRewardType.COMMAND, null, "cmd",
                        signature(consoleCommand("say hi"))))
                .build());
        assertEquals(ActivitySettlementResult.Status.APPLIED, second.getStatus());
        ActivityRewardItem current = activityRepository.listRewardItems(PLAYER, DAY).get(1);
        assertEquals("cmd", current.getRewardId());

        // The deleted reward's row is parked; the newer matching row is what loadPending returns.
        List<ActivityLedgerPort.PendingReward> pending = await(ledger.loadPending(PLAYER, DAY));
        assertEquals(1, pending.size());
        assertEquals("cmd", pending.get(0).getReward().getId());
        ActivityRewardItem parked = itemOf(old.getRecordId());
        assertEquals(ActivityRewardState.UNCERTAIN, parked.getState());
        assertEquals(old.getPolicySignature(), parked.getPolicySignature());
        assertTrue(parked.getDetail().contains("移除"));

        // Count is unchanged: the old row does not reappear on a second load, and tier 2 settled.
        assertEquals(1, await(ledger.loadPending(PLAYER, DAY)).size());
        assertEquals(2, activityRepository.findProgress(PLAYER, DAY).orElseThrow(AssertionError::new)
                .getSettledTiers());
        boolean claimed = await(ledger.claim(pending.get(0)));
        assertTrue(claimed);
    }

    @Test
    public void changedTemplateParksTheCommandRowWithItsOriginalFingerprint() throws Exception {
        settings = settings(consoleCommand("say one"));
        ActivityRewardItem item = settleCommand("cmd", consoleCommand("say one"));

        // A load with the matching policy still sees the row as pending.
        assertEquals(1, await(ledger.loadPending(PLAYER, DAY)).size());

        settings = settings(consoleCommand("say two"));
        assertTrue(await(ledger.loadPending(PLAYER, DAY)).isEmpty());
        ActivityRewardItem parked = itemOf(item.getRecordId());
        assertEquals(ActivityRewardState.UNCERTAIN, parked.getState());
        assertEquals(item.getPolicySignature(), parked.getPolicySignature());
        assertTrue(parked.getDetail().contains("策略已变更"));
        assertTrue(actions.consoleCommands.isEmpty());
    }

    @Test
    public void changedTypeParksTheRowWithAnExplicitTypeReason() throws Exception {
        ActivityRewardItem item = settleMoneyReward("money");
        Map<String, Object> changed = new LinkedHashMap<String, Object>();
        changed.put("id", "money");
        changed.put("type", "PLAYER_EXPERIENCE");
        changed.put("amount", Long.valueOf(100L));
        settings = settings(changed);

        assertTrue(await(ledger.loadPending(PLAYER, DAY)).isEmpty());
        ActivityRewardItem parked = itemOf(item.getRecordId());
        assertEquals(ActivityRewardState.UNCERTAIN, parked.getState());
        assertEquals(item.getPolicySignature(), parked.getPolicySignature());
        assertTrue(parked.getDetail().contains("类型"));
        assertTrue(actions.deposits.isEmpty());
    }

    @Test
    public void unchangedPolicyStillExecutesExactlyOnce() throws Exception {
        ActivityRewardItem item = settleMoneyReward("money");
        List<ActivityLedgerPort.PendingReward> pending = await(ledger.loadPending(PLAYER, DAY));
        assertEquals(1, pending.size());
        ActivityLedgerPort.PendingReward reward = pending.get(0);
        assertEquals(item.getRecordId(), reward.getRecordId());

        assertTrue(await(ledger.claim(reward)));
        assertFalse("a claimed row cannot be claimed twice", await(ledger.claim(reward)));
        assertEquals(ActivityRewardState.IN_PROGRESS, itemOf(item.getRecordId()).getState());
    }

    @Test
    public void staleLocalSnapshotIsNeverExecutedWhenConfigChangedAfterLoad() throws Exception {
        ActivityRewardItem item = settleMoneyReward("money");
        List<ActivityLedgerPort.PendingReward> loaded = await(ledger.loadPending(PLAYER, DAY));
        assertEquals(1, loaded.size());

        // Config changes between load and the dispatch-point claim.
        settings = settings(money(999L));
        assertFalse("the dispatch-point claim re-checks the policy", await(ledger.claim(loaded.get(0))));
        ActivityRewardItem parked = itemOf(item.getRecordId());
        assertEquals(ActivityRewardState.UNCERTAIN, parked.getState());
        assertEquals(item.getPolicySignature(), parked.getPolicySignature());
        assertTrue(actions.deposits.isEmpty());
    }

    /**
     * More than 256 stale pending rows must not starve a later valid row out of loadPending:
     * every stale row is parked on load, so the limit window drains.
     */
    @Test
    public void moreThanTwoHundredFiftySixStaleRowsDoNotStarveALaterValidRow() throws Exception {
        // Seed 300 pending rows under a policy that will no longer be configured.
        settings = settings(money(100L));
        List<ActivityRewardItem> stale = seedPendingMoneyRows(300, 100L);
        // Two real settles restore a progress row to 2 without disturbing the seeded rows.
        ingest(1, "money-first", ActivityRewardType.MONEY, Long.valueOf(100L), signature(money(100L)));
        ingest(2, "money-second", ActivityRewardType.MONEY, Long.valueOf(100L), signature(money(100L)));
        // A row that matches the next configuration sits past the first 256 stale rows.
        ingest(3, "money-new", ActivityRewardType.MONEY, Long.valueOf(500L), signature(money(500L)));
        ActivityRewardItem valid = itemOf(recordIdOf(PLAYER, DAY, 3, "money-new"));
        assertEquals(ActivityRewardState.PENDING, valid.getState());

        // New config: old money(100) rows are stale, money-new (amount 500) is valid.
        Map<String, Object> nextRoot = new LinkedHashMap<String, Object>();
        Map<String, Object> configured = money(500L);
        configured.put("id", "money-new");
        nextRoot.put("enabled", Boolean.TRUE);
        nextRoot.put("interval-minutes", Integer.valueOf(30));
        nextRoot.put("tiers-per-day", Integer.valueOf(4));
        nextRoot.put("timezone", ZONE.getId());
        nextRoot.put("rewards", Collections.singletonList(configured));
        settings = ActivitySettings.fromValues(nextRoot, 5000L, 50L);

        // First load: the 256-window is all stale rows, which are parked as they are seen.
        List<ActivityLedgerPort.PendingReward> first = await(ledger.loadPending(PLAYER, DAY));
        assertTrue(first.isEmpty());
        int parkedAfterFirst = 0;
        for (ActivityRewardItem item : stale) {
            ActivityRewardItem row = itemOf(item.getRecordId());
            if (row.getState() == ActivityRewardState.UNCERTAIN) {
                parkedAfterFirst++;
                assertEquals(item.getPolicySignature(), row.getPolicySignature());
            }
        }
        assertEquals("the first load parks the whole 256-row window", 256, parkedAfterFirst);

        // Second load: the remaining 44 stale rows are parked and the valid row is returned.
        List<ActivityLedgerPort.PendingReward> second = await(ledger.loadPending(PLAYER, DAY));
        assertEquals(1, second.size());
        assertEquals("money-new", second.get(0).getReward().getId());
        assertEquals(500L, second.get(0).getReward().getAmount());
        int parkedAfterSecond = 0;
        for (ActivityRewardItem item : stale) {
            if (itemOf(item.getRecordId()).getState() == ActivityRewardState.UNCERTAIN) {
                parkedAfterSecond++;
            }
        }
        assertEquals("every stale row is parked", 300, parkedAfterSecond);
    }

    // ------------------------------------------------------------------ fixtures

    private ActivityRewardItem settleMoneyReward(String rewardId) {
        return ingest(1, rewardId, ActivityRewardType.MONEY, Long.valueOf(100L), signature(money(100L)));
    }

    private ActivityRewardItem settleCommand(String rewardId, Map<String, Object> reward) {
        return ingest(1, rewardId, ActivityRewardType.COMMAND, null, signature(reward));
    }

    private ActivityRewardItem ingest(int tier, String rewardId, ActivityRewardType type, Long amount,
                                      String signature) {
        // settle() requires the tier to be exactly one above the stored tier count.
        int settled = activityRepository.findProgress(PLAYER, DAY)
                .map(ActivityProgress::getSettledTiers).orElse(0);
        int requestTier = tier <= settled ? settled + 1 : tier;
        if (requestTier != settled + 1) {
            advanceSettledTiers(requestTier - 1);
        }
        ActivitySettlementRequest request = ActivitySettlementRequest.builder(PLAYER, DAY, requestTier, GUILD_ID)
                .intervalMillis(60000L).accumulatedMillis(60000L * requestTier).dailyTierLimit(1000)
                .reward(new ActivityRewardSpec(type, amount, rewardId, signature))
                .build();
        ActivitySettlementResult result = activityRepository.settle(request);
        assertTrue("status=" + result.getStatus() + " tier=" + requestTier + " settled=" + result.getSettledTiers(),
                result.isApplied());
        for (ActivityRewardItem item : result.getRewardItems()) {
            if (rewardId.equals(item.getRewardId())) {
                return item;
            }
        }
        throw new AssertionError("settled reward not found: " + rewardId);
    }

    private void advanceSettledTiers(int target) {
        try (java.sql.Connection connection = repository.getDataSource().getConnection();
             java.sql.PreparedStatement statement = connection.prepareStatement(
                     "UPDATE " + ActivitySchema.TABLE_PROGRESS + " SET settled_tiers=?"
                             + " WHERE player_uuid=? AND activity_date=?")) {
            statement.setInt(1, target);
            statement.setString(2, PLAYER.toString());
            statement.setString(3, DAY.toString());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Inserts 300 pending rows directly (one per tier would exceed the tier limit). */
    private List<ActivityRewardItem> seedPendingMoneyRows(int count, long amount) throws SQLException {
        String signature = signature(money(amount));
        try (Connection connection = repository.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            String insert = "INSERT INTO " + ActivitySchema.TABLE_REWARD_ITEMS
                    + " (settlement_id,item_index,reward_type,player_uuid,guild_id,activity_date,tier_index,amount,"
                    + "reward_id,record_id,state,attempts,detail,created_at,updated_at,policy_signature)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
            for (int index = 0; index < count; index++) {
                String rewardId = "stale-" + index;
                String recordId = PLAYER + "|" + DAY + "|1|" + rewardId;
                try (java.sql.PreparedStatement statement = connection.prepareStatement(insert)) {
                    statement.setLong(1, 1000L + index);
                    statement.setInt(2, 0);
                    statement.setString(3, "MONEY");
                    statement.setString(4, PLAYER.toString());
                    statement.setLong(5, GUILD_ID);
                    statement.setString(6, DAY.toString());
                    statement.setInt(7, 1);
                    statement.setLong(8, 100L);
                    statement.setString(9, rewardId);
                    statement.setString(10, recordId);
                    statement.setString(11, "PENDING");
                    statement.setInt(12, 0);
                    statement.setString(13, null);
                    statement.setLong(14, 1L + index);
                    statement.setLong(15, 1L + index);
                    statement.setString(16, signature);
                    statement.executeUpdate();
                }
            }
            connection.commit();
            connection.setAutoCommit(true);
        }
        List<ActivityRewardItem> seeded = new ArrayList<ActivityRewardItem>();
        for (ActivityRewardItem item : activityRepository.listRewardItems(PLAYER, DAY)) {
            if (item.getRewardId().startsWith("stale-")) {
                seeded.add(item);
            }
        }
        assertEquals(count, seeded.size());
        return seeded;
    }

    private ActivityRewardItem itemOf(String recordId) {
        for (ActivityRewardItem item : activityRepository.listRewardItems(PLAYER, DAY)) {
            if (recordId.equals(item.getRecordId())) {
                return item;
            }
        }
        throw new AssertionError("item not found: " + recordId);
    }

    private static String recordIdOf(UUID player, LocalDate day, int tier, String rewardId) {
        return GuildActivityRepository.recordId(player, day, tier, rewardId);
    }

    private static String signature(Map<String, Object> rewardValues) {
        String type = String.valueOf(rewardValues.get("type")).toUpperCase();
        long amount = rewardValues.get("amount") == null ? 0L : ((Number) rewardValues.get("amount")).longValue();
        boolean command = "COMMAND".equals(type);
        String executor = command && rewardValues.get("executor") != null
                ? String.valueOf(rewardValues.get("executor")).toUpperCase() : "null";
        String opAccount = command && "OP".equals(executor)
                ? String.valueOf(rewardValues.get("op-account")) : "null";
        String rawCommand = command ? String.valueOf(rewardValues.get("command")) : "";
        String policy = type + '\n' + amount + '\n' + executor + '\n' + opAccount + '\n' + rawCommand;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(policy.getBytes(StandardCharsets.UTF_8));
            StringBuilder text = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                text.append(Character.forDigit((value >>> 4) & 15, 16));
                text.append(Character.forDigit(value & 15, 16));
            }
            return text.toString();
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Map<String, Object> money(long amount) {
        Map<String, Object> reward = new LinkedHashMap<String, Object>();
        reward.put("id", "money");
        reward.put("type", "MONEY");
        reward.put("amount", Long.valueOf(amount));
        return reward;
    }

    private static Map<String, Object> consoleCommand(String command) {
        Map<String, Object> reward = new LinkedHashMap<String, Object>();
        reward.put("id", "cmd");
        reward.put("type", "COMMAND");
        reward.put("executor", "CONSOLE");
        reward.put("command", command);
        return reward;
    }

    private static ActivitySettings settings(Map<String, Object> reward) {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("enabled", Boolean.TRUE);
        root.put("interval-minutes", Integer.valueOf(30));
        root.put("tiers-per-day", Integer.valueOf(4));
        root.put("timezone", ZONE.getId());
        root.put("rewards", Collections.singletonList(reward));
        return ActivitySettings.fromValues(root, 5000L, 50L);
    }

    private void drain() throws Exception {
        for (int round = 0; round < 128; round++) {
            await(operations.storageTask(() -> null));
            int before = callbacksRun;
            Runnable callback;
            while ((callback = primaryQueue.poll()) != null) {
                callbacksRun++;
                callback.run();
            }
            if (before == callbacksRun) {
                return;
            }
        }
    }

    private static final SchemaExtension ACTIVITY_EXTENSION = new SchemaExtension() {
        @Override public String name() { return ActivitySchema.NAME; }

        @Override public void create(Connection connection, DatabaseDialect dialect) throws SQLException {
            ActivitySchema.create(connection, dialect);
        }

        @Override public List<String> tables() { return Arrays.asList(ActivitySchema.TABLES); }
    };

    /** External effects; records anything that would actually be paid out. */
    private final class RecordingActions implements ActivityExternalActions {
        final List<String> deposits = new ArrayList<String>();
        final List<String> consoleCommands = new ArrayList<String>();

        @Override public boolean economyAvailable() { return true; }
        @Override public boolean isOnline(UUID playerId) { return online.contains(playerId); }
        @Override public String playerName(UUID playerId) { return "player"; }

        @Override public boolean depositMoney(UUID playerId, long amount) {
            deposits.add(playerId + ":" + amount);
            return true;
        }

        @Override public void givePlayerExperience(UUID playerId, int amount) { }
        @Override public boolean runConsoleCommand(String command) { consoleCommands.add(command); return true; }
        @Override public boolean canRunOperatorCommand(UUID account) { return true; }
        @Override public boolean runOperatorCommand(UUID account, String command) {
            consoleCommands.add(account + ":" + command);
            return true;
        }
    }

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

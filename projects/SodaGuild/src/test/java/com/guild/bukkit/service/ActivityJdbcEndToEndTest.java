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
import com.guild.persistence.ActivitySchema;
import com.guild.persistence.DatabaseDialect;
import com.guild.persistence.GuildActivityRepository;
import com.guild.persistence.SchemaExtension;
import com.guild.persistence.StorageConfig;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end wiring regression for the guild-online activity module.
 *
 * <p>Everything below the runtime is real: a SQLite database, {@link JdbcActivityLedgerPort} over it,
 * and the plugin's single database writer {@link AsyncGuildOperations}. Only the pieces that would
 * need a running Minecraft server are stubbed (scheduler, clock, external actions, online set, the
 * main-thread hand-off), so the test exercises exactly the asynchronous JDBC chain the plugin uses.</p>
 *
 * <p>It lives in this package because the {@link AsyncGuildOperations} test constructor — the seam
 * that lets a fake main thread drive the real writer — is package visible on purpose.</p>
 */
public final class ActivityJdbcEndToEndTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long MINUTE_MILLIS = 60000L;
    private static final long GUILD_ID = 1L;

    private static final UUID LEADER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID MEMBER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID THIRD = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final UUID OPERATOR = UUID.fromString("33333333-3333-4333-8333-333333333333");

    private static final Logger QUIET = Logger.getLogger("SodaGuildActivityJdbcTest");

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private final Thread primary = Thread.currentThread();
    /** Waits delivered to the primary thread, in place of the Bukkit scheduler. */
    private final LinkedBlockingQueue<Runnable> primaryQueue = new LinkedBlockingQueue<Runnable>();
    /** The activity runtime's single armed task. */
    private final FakeTime time = new FakeTime(midday());
    private final FakeScheduler scheduler = new FakeScheduler(time);
    private final RecordingNotifier notifier = new RecordingNotifier();
    private final RecordingActions actions = new RecordingActions();
    private final Set<UUID> online = new LinkedHashSet<UUID>();
    private final Executor primaryExecutor = primaryQueue::add;
    private int callbacksRun;

    private Path database;
    private JdbcGuildRepositoryAdapter repository;
    private BukkitGuildService service;
    private AsyncGuildOperations operations;
    private JdbcActivityLedgerPort ledger;
    private GuildActivityRepository activityRepository;
    private ActivitySettings settings;
    private ActivityRuntime runtime;

    @Before
    public void setUp() throws Exception {
        database = folder.newFolder("data").toPath().resolve("guilds.db");
        settings = settings(30, 4, Collections.<Object>singletonList(guildExperienceReward(50L)));
        openStorage();
    }

    private void openStorage() throws Exception {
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
    }

    @After
    public void tearDown() throws Exception {
        try {
            if (runtime != null) {
                runtime.stop();
                runtime = null;
            }
            if (operations != null) {
                await(operations.shutdown());
                operations = null;
            }
        } finally {
            if (repository != null) {
                repository.close();
                repository = null;
            }
        }
    }

    /** Verifies that the stored remainder resumes after reopening the runtime and database. */
    @Test
    public void firstTierOfAnAdoptedMemberIsStoredAndSurvivesARestart() throws Exception {
        settings = settings(3, 4, Collections.<Object>singletonList(guildExperienceReward(50L)));
        long interval = 3L * MINUTE_MILLIS;
        createGuild("Alpha", LEADER);
        goOnline(LEADER);
        startRuntime();
        advance(interval);

        assertEquals(1, storedTiers(LEADER));
        assertEquals(50L, storedGuildExperience());
        assertEquals(50L, service.findById(GUILD_ID).get().getExperience());
        assertEquals(1, notifier.count("tier:1/4"));
        assertTrue(runtime.playersNeedingAttention().isEmpty());

        advance(interval / 2L);
        quit(LEADER);
        tearDown();
        time.advance(interval / 2L);
        openStorage();
        goOnline(LEADER);
        startRuntime();

        assertEquals(1, runtime.status(LEADER).getSettledTiers());
        assertEquals(interval / 2L, runtime.status(LEADER).getAccumulatedMillis());
        advance(interval / 2L);
        assertEquals(2, storedTiers(LEADER));
        assertEquals(100L, storedGuildExperience());
        assertEquals(0L, runtime.status(LEADER).getAccumulatedMillis());
    }

    /**
     * Several members of one guild reach their tier in the same scheduler run. Every settlement must
     * commit: a guild-wide reservation that rejects the second one would leave that member paused.
     */
    @Test
    public void membersOfOneGuildSettlingTogetherAllCommit() throws Exception {
        createGuild("Alpha", LEADER, MEMBER, THIRD);
        goOnline(LEADER);
        goOnline(MEMBER);
        goOnline(THIRD);

        startRuntime();
        advance(30L * MINUTE_MILLIS + 10000L);

        assertEquals(1, storedTiers(LEADER));
        assertEquals(1, storedTiers(MEMBER));
        assertEquals(1, storedTiers(THIRD));
        assertEquals(150L, storedGuildExperience());
        assertEquals(3, notifier.count("tier:1/4"));
        assertTrue("a rejected settlement pauses its member: " + runtime.playersNeedingAttention(),
                runtime.playersNeedingAttention().isEmpty());

        advance(30L * MINUTE_MILLIS);
        assertEquals(2, storedTiers(LEADER));
        assertEquals(2, storedTiers(MEMBER));
        assertEquals(2, storedTiers(THIRD));
        assertEquals(300L, storedGuildExperience());
        // The per-member contribution follows the same total.
        assertEquals(100L, storedContribution(MEMBER));
        assertEquals(100L, storedContribution(THIRD));
    }

    /**
     * A tier with two external rewards. The first item's write-back is produced on the writer thread;
     * the second item must still be claimed and dispatched from there, and neither may run twice.
     */
    @Test
    public void bothItemsOfATwoRewardTierAreDispatchedAndRecordedOnce() throws Exception {
        createGuild("Alpha", LEADER);
        goOnline(LEADER);
        settings = settings(30, 4, Arrays.<Object>asList(money(500L),
                consoleCommand("say %player% tier-%tier% guild-%guild_id%")));
        actions.online.add(LEADER);

        startRuntime();
        advance(30L * MINUTE_MILLIS);

        assertEquals(1, storedTiers(LEADER));
        assertEquals(Collections.singletonList(LEADER + ":500"), actions.deposits);
        assertEquals(Collections.singletonList("say " + actions.playerName(LEADER) + " tier-1 guild-" + GUILD_ID),
                actions.consoleCommands);
        assertEquals("every effect must run on the primary thread", Collections.<String>emptyList(),
                actions.primaryViolations);

        ActivityLedgerPort.DayReport report = await(ledger.report(LEADER, day()));
        assertEquals(1, report.getSettledTiers());
        assertEquals(2, report.getLines().size());
        for (ActivityLedgerPort.RewardLine line : report.getLines()) {
            assertEquals(line.getRewardId(), ActivityLedgerPort.RewardStatus.SUCCEEDED, line.getStatus());
        }
        assertTrue(report.getOutstanding().isEmpty());

        // A rejoin must not find anything pending, so nothing is paid a second time.
        time.advance(5L * MINUTE_MILLIS);
        quit(LEADER);
        goOnline(LEADER);
        runtime.onPlayerJoin(LEADER);
        drain();
        assertEquals(1, actions.deposits.size());
        assertEquals(1, actions.consoleCommands.size());
    }

    /**
     * The external conditions are missing when the tier settles: no economy and no usable operator
     * account. Both items must be released back to {@code PENDING} rather than left claimed, and a
     * later join must pay each of them exactly once after recovery.
     */
    @Test
    public void heldItemsStayPendingAndArePaidExactlyOnceAfterRecovery() throws Exception {
        createGuild("Alpha", LEADER);
        goOnline(LEADER);
        settings = settings(30, 4, Arrays.<Object>asList(money(500L), operatorCommand("say %player%")));
        actions.online.add(LEADER);
        actions.economyAvailable = false;
        actions.operatorAvailable = false;

        startRuntime();
        advance(30L * MINUTE_MILLIS);

        assertEquals(1, storedTiers(LEADER));
        assertTrue(actions.deposits.isEmpty());
        assertTrue(actions.operatorCommands.isEmpty());
        assertEquals(1, notifier.count("held:"));

        ActivityLedgerPort.DayReport held = await(ledger.report(LEADER, day()));
        assertEquals(2, held.getLines().size());
        for (ActivityLedgerPort.RewardLine line : held.getLines()) {
            assertEquals(line.getRewardId(), ActivityLedgerPort.RewardStatus.PENDING, line.getStatus());
        }
        assertEquals(2, await(ledger.loadPending(LEADER, day())).size());

        actions.economyAvailable = true;
        actions.operatorAvailable = true;
        time.advance(1L * MINUTE_MILLIS);
        quit(LEADER);
        goOnline(LEADER);
        runtime.onPlayerJoin(LEADER);
        drain();

        assertEquals(Collections.singletonList(LEADER + ":500"), actions.deposits);
        assertEquals(Collections.singletonList(OPERATOR + ":say " + actions.playerName(LEADER)),
                actions.operatorCommands);
        assertTrue(await(ledger.loadPending(LEADER, day())).isEmpty());

        ActivityLedgerPort.DayReport paid = await(ledger.report(LEADER, day()));
        assertEquals(2, paid.getLines().size());
        for (ActivityLedgerPort.RewardLine line : paid.getLines()) {
            assertEquals(line.getRewardId(), ActivityLedgerPort.RewardStatus.SUCCEEDED, line.getStatus());
        }

        // Another join finds nothing pending, so nothing is paid again.
        time.advance(1L * MINUTE_MILLIS);
        quit(LEADER);
        goOnline(LEADER);
        runtime.onPlayerJoin(LEADER);
        drain();
        assertEquals(1, actions.deposits.size());
        assertEquals(1, actions.operatorCommands.size());
    }

    // ------------------------------------------------------------------ driving the chain

    private void startRuntime() throws Exception {
        runtime = newRuntime();
        runtime.start();
        assertTrue("the runtime must start", runtime.isRunning());
        drain();
    }

    private ActivityRuntime newRuntime() {
        return new ActivityRuntime(settings, scheduler, ledger, new CacheGuildLookup(),
                new ActivityRewardDispatcher(actions, ledger, primaryExecutor, QUIET), notifier,
                primaryExecutor, time, QUIET);
    }

    private void advance(long millis) throws Exception {
        long target = time.currentTimeMillis() + millis;
        int runs = 0;
        while (scheduler.deadline() <= target) {
            assertTrue("too many scheduled activity runs", ++runs < 1024);
            time.advance(scheduler.deadline() - time.currentTimeMillis());
            scheduler.fire();
            drain();
        }
        time.advance(target - time.currentTimeMillis());
    }

    private void quit(UUID playerId) throws Exception {
        online.remove(playerId);
        runtime.onPlayerQuit(playerId);
        drain();
    }

    private void goOnline(UUID playerId) {
        online.add(playerId);
    }

    /** One writer fence per round captures the primary-thread callbacks already queued by that writer. */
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
        fail("the asynchronous activity chain did not quiesce");
    }

    /** The runtime's narrow view: membership from the published cache, presence from the test. */
    private final class CacheGuildLookup implements ActivityGuildLookup {
        @Override
        public long guildOf(UUID playerId) {
            return service.findByMember(playerId).isPresent() ? GUILD_ID : 0L;
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online.contains(playerId);
        }

        @Override
        public Collection<UUID> onlinePlayers() {
            return new ArrayList<UUID>(online);
        }
    }

    /** Records the one armed task and its wall-clock deadline. */
    private static final class FakeScheduler implements ActivityScheduler {
        private final FakeTime time;
        private Runnable task;
        private long deadline;

        FakeScheduler(FakeTime time) {
            this.time = time;
        }

        @Override
        public Handle schedule(long delayMillis, Runnable task) {
            this.task = task;
            deadline = time.currentTimeMillis() + Math.max(1L, delayMillis);
            return () -> {
                if (this.task == task) {
                    this.task = null;
                }
            };
        }

        long deadline() {
            return task == null ? Long.MAX_VALUE : deadline;
        }

        void fire() {
            Runnable armed = task;
            task = null;
            armed.run();
        }
    }

    /** A monotonic and wall clock advanced together by the test. */
    private static final class FakeTime implements TimeSource {
        private long millis;
        private long nanos;

        FakeTime(long startMillis) {
            this.millis = startMillis;
            this.nanos = startMillis * 1000000L;
        }

        @Override
        public long nanoTime() {
            return nanos;
        }

        @Override
        public long currentTimeMillis() {
            return millis;
        }

        void advance(long millis) {
            this.millis += millis;
            this.nanos += millis * 1000000L;
        }
    }

    /** External effects; every one must happen on the primary thread. */
    private final class RecordingActions implements ActivityExternalActions {
        final List<String> deposits = new ArrayList<String>();
        final List<String> consoleCommands = new ArrayList<String>();
        final List<String> operatorCommands = new ArrayList<String>();
        final List<String> primaryViolations = new ArrayList<String>();
        final Set<UUID> online = new LinkedHashSet<UUID>();
        boolean economyAvailable = true;
        boolean operatorAvailable = true;

        @Override
        public boolean economyAvailable() {
            return economyAvailable;
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online.contains(playerId);
        }

        @Override
        public String playerName(UUID playerId) {
            return "player-" + playerId.toString().substring(0, 8);
        }

        @Override
        public boolean depositMoney(UUID playerId, long amount) {
            requirePrimary("depositMoney");
            deposits.add(playerId + ":" + amount);
            return true;
        }

        @Override
        public void givePlayerExperience(UUID playerId, int amount) {
            requirePrimary("givePlayerExperience");
        }

        @Override
        public boolean runConsoleCommand(String command) {
            requirePrimary("runConsoleCommand");
            consoleCommands.add(command);
            return true;
        }

        @Override
        public boolean canRunOperatorCommand(UUID account) {
            return operatorAvailable;
        }

        @Override
        public boolean runOperatorCommand(UUID account, String command) {
            requirePrimary("runOperatorCommand");
            operatorCommands.add(account + ":" + command);
            return true;
        }

        private void requirePrimary(String effect) {
            if (Thread.currentThread() != primary) {
                primaryViolations.add(effect);
            }
        }
    }

    /** Records notices so "exactly once" can be asserted. */
    private static final class RecordingNotifier implements ActivityNotifier {
        final List<String> events = new ArrayList<String>();

        @Override
        public void onTierSettled(UUID playerId, int tier, int tiersPerDay, List<String> rewards) {
            events.add("tier:" + tier + "/" + tiersPerDay);
        }

        @Override
        public void onDailyLimitReached(UUID playerId, int tiersPerDay) {
            events.add("limit:" + tiersPerDay);
        }

        @Override
        public void onRewardsHeld(UUID playerId, int count, String reason) {
            events.add("held:" + count + ":" + reason);
        }

        @Override
        public void onRewardsNeedingReconciliation(UUID playerId, String detail) {
            events.add("reconcile:" + detail);
        }

        int count(String prefix) {
            int total = 0;
            for (String event : events) {
                if (event.startsWith(prefix)) {
                    total++;
                }
            }
            return total;
        }
    }

    // ------------------------------------------------------------------ database fixtures

    /** The activity tables, created through the same migration entry point the plugin uses. */
    private static final SchemaExtension ACTIVITY_EXTENSION = new SchemaExtension() {
        @Override
        public String name() {
            return ActivitySchema.NAME;
        }

        @Override
        public void create(Connection connection, DatabaseDialect dialect) throws SQLException {
            ActivitySchema.create(connection, dialect);
        }

        @Override
        public List<String> tables() {
            return Arrays.asList(ActivitySchema.TABLES);
        }
    };

    private void createGuild(String name, UUID owner, UUID... members) throws Exception {
        Guild prepared = new Guild(new GuildId(0L), new GuildName(name), owner);
        for (UUID member : members) {
            prepared.addMember(member);
        }
        Guild stored = await(operations.storageTask(() -> repository.create(prepared)));
        assertEquals(GUILD_ID, stored.getId().value());
        service.publishCreated(stored);
    }

    private int storedTiers(UUID playerId) {
        return activityRepository.findProgress(playerId, day())
                .orElseThrow(() -> new AssertionError("no stored progress for " + playerId))
                .getSettledTiers();
    }

    private long storedGuildExperience() throws SQLException {
        return singleLong("SELECT experience FROM guilds WHERE guild_id=" + GUILD_ID);
    }

    private long storedContribution(UUID playerId) throws SQLException {
        return singleLong("SELECT total_contribution FROM guild_members WHERE guild_id=" + GUILD_ID
                + " AND player_uuid='" + playerId + "'");
    }

    private long singleLong(String sql) throws SQLException {
        try (Connection connection = repository.getDataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            return rows.next() ? rows.getLong(1) : 0L;
        }
    }

    // ------------------------------------------------------------------ settings and time

    private static Map<String, Object> guildExperienceReward(long amount) {
        Map<String, Object> reward = new LinkedHashMap<String, Object>();
        reward.put("type", "GUILD_EXPERIENCE");
        reward.put("amount", Long.valueOf(amount));
        return reward;
    }

    private static Map<String, Object> money(long amount) {
        Map<String, Object> reward = new LinkedHashMap<String, Object>();
        reward.put("type", "MONEY");
        reward.put("amount", Long.valueOf(amount));
        return reward;
    }

    private static Map<String, Object> consoleCommand(String command) {
        Map<String, Object> reward = new LinkedHashMap<String, Object>();
        reward.put("type", "COMMAND");
        reward.put("executor", "CONSOLE");
        reward.put("command", command);
        return reward;
    }

    private static Map<String, Object> operatorCommand(String command) {
        Map<String, Object> reward = new LinkedHashMap<String, Object>();
        reward.put("type", "COMMAND");
        reward.put("executor", "OP");
        reward.put("op-account", OPERATOR.toString());
        reward.put("command", command);
        return reward;
    }

    private static ActivitySettings settings(int intervalMinutes, int tiersPerDay, List<Object> rewards) {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("enabled", Boolean.TRUE);
        root.put("interval-minutes", Integer.valueOf(intervalMinutes));
        root.put("tiers-per-day", Integer.valueOf(tiersPerDay));
        root.put("timezone", ZONE.getId());
        root.put("rewards", rewards);
        return ActivitySettings.fromValues(root, 5000L, 50L);
    }

    private static LocalDate day() {
        return LocalDate.of(2024, 1, 15);
    }

    private static long midday() {
        return ZonedDateTime.of(2024, 1, 15, 12, 0, 0, 0, ZONE).toInstant().toEpochMilli();
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        try {
            return future.get(15L, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw failure;
        }
    }
}
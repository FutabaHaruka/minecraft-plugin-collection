package com.guild.bukkit.service;

import com.guild.api.GuildAPI;
import com.guild.bukkit.LegacyGuildApiAdapter;
import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;
import com.guild.persistence.PersistenceException.CommitUncertainException;
import org.junit.After;
import org.junit.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.Assert.*;

public class AsyncGuildOperationsTest {
    private static final long ID = 1L;
    private final UUID owner = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private final Thread primary = Thread.currentThread();
    private final BlockingQueue<Runnable> scheduled = new LinkedBlockingQueue<Runnable>();
    private final Guild stored = new Guild(new GuildId(ID), new GuildName("Example"), owner);
    private final FakeRepository repository = new FakeRepository();
    private final BukkitGuildService service = new BukkitGuildService(repository, () -> Thread.currentThread() == primary);
    private final FakeEconomy economy = new FakeEconomy();
    private volatile boolean enabled = true;
    private volatile boolean rejectDispatch;
    private final AsyncGuildOperations operations = new AsyncGuildOperations(service, repository, GuildValidationPolicy.coreLimits(),
            () -> Thread.currentThread() == primary, () -> enabled, task -> {
                if (rejectDispatch) throw new IllegalStateException("Synthetic scheduler rejection");
                scheduled.add(task);
            }, (task, delay) -> { }, Logger.getLogger("SodaGuildRuntimeTest"));

    @After
    public void shutDown() throws Exception {
        repository.resumeSave.countDown();
        repository.resumeBank.countDown();
        operations.shutdown().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void committedBalanceReplacesStaleCacheWithoutRefund() throws Exception {
        start();
        stored.setBankBalance(75L);
        assertEquals(Long.valueOf(100L), await(operations.deposit(ID, owner, 25L, economy)));
        assertEquals(100L, service.findById(ID).get().getBankBalance());
        assertEquals(1, economy.charges);
        assertEquals(0, economy.credits);
        assertEquals(Collections.singletonList("player_deposit"), repository.bankReasons);
    }

    @Test
    public void committedDepositRemainsSuccessfulWhenSchedulingFails() throws Exception {
        start();
        rejectDispatch = true;
        assertEquals(Long.valueOf(25L), operations.deposit(ID, owner, 25L, economy).get(5, TimeUnit.SECONDS));
        assertEquals(0, economy.credits);
        try {
            operations.setMotd(ID, "Unsafe snapshot");
            fail("Expected writes to the stale guild to be blocked");
        } catch (GuildServiceException expected) {
            assertTrue(expected.getMessage().contains("缓存"));
        }
    }

    @Test
    public void paidUpgradeKeepsCommittedResultWhenSchedulingFails() throws Exception {
        stored.setExperience(500L);
        start();
        rejectDispatch = true;
        GuildView upgraded = operations.upgrade(ID, owner, new GuildUpgradeRules(5, 100L, 25L), economy)
                .get(5, TimeUnit.SECONDS);
        assertEquals(2, upgraded.getLevel());
        assertEquals(2, repository.saved.getLevel());
        assertEquals(1, economy.charges);
        assertEquals(0, economy.credits);
    }

    @Test
    public void definiteBankFailureRefundsOnceAndUnknownCommitDoesNotRefund() throws Exception {
        start();
        repository.nextBankFailure = new IllegalArgumentException("Synthetic rejection");
        assertNotNull(expectFailure(operations.deposit(ID, owner, 25L, economy)));
        assertEquals(1, economy.credits);
        repository.nextBankFailure = new CommitUncertainException(new SQLException("Synthetic acknowledgement failure"));
        assertTrue(expectFailure(operations.deposit(ID, owner, 25L, economy)).getMessage().contains("核对"));
        assertEquals(2, economy.charges);
        assertEquals(1, economy.credits);
        assertEquals(Arrays.asList("player_deposit", "player_deposit"), repository.bankReasons);
    }

    @Test
    public void withdrawalUsesStoredBalanceAndRestoresExactlyOnceWhenVaultDeclines() throws Exception {
        start();
        stored.setBankBalance(75L);
        economy.creditAccepted = false;
        assertTrue(expectFailure(operations.withdraw(ID, owner, 25L, economy)).getMessage().contains("退回"));
        assertEquals(75L, stored.getBankBalance());
        assertEquals(75L, service.findById(ID).get().getBankBalance());
        assertEquals(1, economy.credits);
        assertEquals(Arrays.asList("player_withdraw", "withdraw_compensation"), repository.bankReasons);
    }

    @Test
    public void unknownVaultPayoutDoesNotAutomaticallyRestoreBank() throws Exception {
        stored.setBankBalance(75L);
        start();
        economy.throwOnCredit = true;
        assertTrue(expectFailure(operations.withdraw(ID, owner, 25L, economy)).getMessage().contains("核对"));
        assertEquals(50L, stored.getBankBalance());
        assertEquals(1, economy.credits);
        assertEquals(Collections.singletonList("player_withdraw"), repository.bankReasons);
    }

    @Test
    public void withdrawalSettlesOnPrimaryThreadDuringDisableEvenIfScheduledTaskIsCancelled() throws Exception {
        stored.setBankBalance(75L);
        start();
        CompletableFuture<Long> withdrawal = operations.withdraw(ID, owner, 25L, economy);
        Runnable cancelledByDisable = scheduled.poll(5, TimeUnit.SECONDS);
        assertNotNull(cancelledByDisable);
        enabled = false;
        operations.shutdown().get(5, TimeUnit.SECONDS);
        cancelledByDisable.run();
        assertEquals(Long.valueOf(50L), withdrawal.get(5, TimeUnit.SECONDS));
        assertEquals(1, economy.credits);
        assertTrue(repository.closed);
    }

    @Test
    public void schedulerRejectionNeverRunsWithdrawalSettlementOffThread() throws Exception {
        stored.setBankBalance(75L);
        start();
        rejectDispatch = true;
        assertTrue(expectFailure(operations.withdraw(ID, owner, 25L, economy)).getMessage().contains("核对"));
        assertEquals(50L, stored.getBankBalance());
        assertEquals(0, economy.credits);
        assertEquals(Collections.singletonList("player_withdraw"), repository.bankReasons);
    }

    @Test
    public void freeApiUpgradeCompletesAwayFromShutdownThread() throws Exception {
        stored.setExperience(500L);
        start();
        GuildAPI api = new LegacyGuildApiAdapter(service, operations, economy, new GuildUpgradeRules(5, 100L, 0L));
        CompletableFuture<Integer> upgraded = api.upgradeGuildAsync(ID, owner).thenApply(guild -> {
            assertNotSame(primary, Thread.currentThread());
            return Integer.valueOf(guild.getLevel());
        });
        assertNotNull(scheduled.poll(5, TimeUnit.SECONDS));
        enabled = false;
        operations.shutdown().get(5, TimeUnit.SECONDS);
        assertEquals(Integer.valueOf(2), upgraded.get(5, TimeUnit.SECONDS));
        assertEquals(0, economy.charges);
    }

    @Test
    public void unavailableApiReturnsFailedFutureWithoutChargingVault() throws Exception {
        stored.setExperience(500L);
        start();
        GuildAPI api = new LegacyGuildApiAdapter(service, operations, economy, new GuildUpgradeRules(5, 100L, 25L));
        enabled = false;
        operations.shutdown().get(5, TimeUnit.SECONDS);
        assertTrue(expectFailure(api.upgradeGuildAsync(ID, owner)).getMessage().contains("关闭"));
        assertEquals(0, economy.charges);
        assertEquals(0, economy.credits);
    }

    @Test
    public void shutdownCompletesStartupWhenItsScheduledTaskIsCancelled() throws Exception {
        CompletableFuture<List<Guild>> loading = operations.openAndLoad();
        Runnable cancelledByDisable = scheduled.poll(5, TimeUnit.SECONDS);
        assertNotNull(cancelledByDisable);
        enabled = false;
        operations.shutdown().get(5, TimeUnit.SECONDS);
        cancelledByDisable.run();
        assertNotNull(expectFailure(loading));
        assertTrue(repository.closed);
    }

    @Test
    public void withdrawalThatExceedsShutdownBudgetSettlesWithoutAttemptingVaultOffThread() throws Exception {
        stored.setBankBalance(75L);
        start();
        repository.blockBank = true;
        CompletableFuture<Long> withdrawal = operations.withdraw(ID, owner, 25L, economy);
        assertTrue(repository.bankStarted.await(5, TimeUnit.SECONDS));
        enabled = false;
        long before = System.nanoTime();
        CompletableFuture<Void> stopped = operations.shutdown();
        assertTrue("Writer waits share a single budget", System.nanoTime() - before < TimeUnit.MILLISECONDS.toNanos(3500L));
        assertFalse(repository.closed);
        repository.resumeBank.countDown();
        stopped.get(5, TimeUnit.SECONDS);
        assertTrue(expectFailure(withdrawal).getMessage().contains("核对"));
        assertEquals(50L, stored.getBankBalance());
        assertEquals(0, economy.credits);
    }

    @Test
    public void shutdownQueuesExperienceBehindRegularDatabaseWriteWithoutWaitingForPublication() throws Exception {
        start();
        repository.blockSave = true;
        CompletableFuture<Void> update = operations.setMotd(ID, "Updated");
        assertTrue(repository.saveStarted.await(5, TimeUnit.SECONDS));
        operations.addExperience(owner, 12L);
        enabled = false;
        CompletableFuture<Void> stopped = operations.shutdown();
        assertFalse(stopped.isDone());
        assertFalse(repository.closed);
        repository.resumeSave.countDown();
        stopped.get(5, TimeUnit.SECONDS);
        assertEquals(Arrays.asList("save", "experience", "flush", "close"), repository.lifecycle);
        assertEquals(12L, stored.getExperience());
        assertTrue(expectFailure(update).getMessage().contains("已提交"));
    }

    @Test
    public void committedExperienceIsNotRepeatedAfterCacheDispatchFailure() throws Exception {
        start();
        operations.addExperience(owner, 12L);
        rejectDispatch = true;
        operations.flushPendingExperience();
        assertTrue(repository.experienceStarted.await(5, TimeUnit.SECONDS));
        operations.shutdown().get(5, TimeUnit.SECONDS);
        assertEquals(12L, stored.getExperience());
        assertEquals(Arrays.asList("experience", "flush", "close"), repository.lifecycle);
    }

    @Test
    public void failedExperienceIsRetainedForTheFinalWriterDrain() throws Exception {
        start();
        repository.failNextExperience = true;
        operations.addExperience(owner, 12L);
        operations.flushPendingExperience();
        assertTrue(repository.experienceStarted.await(5, TimeUnit.SECONDS));
        operations.shutdown().get(5, TimeUnit.SECONDS);
        assertEquals(12L, stored.getExperience());
        assertEquals(Arrays.asList("experience", "experience", "flush", "close"), repository.lifecycle);
    }

    private void start() throws Exception {
        service.startWithLoaded(await(operations.openAndLoad()));
    }

    private Throwable expectFailure(CompletableFuture<?> future) throws Exception {
        try {
            await(future);
            fail("Expected the operation to fail");
            return null;
        } catch (ExecutionException failure) {
            return failure.getCause();
        }
    }

    private <T> T await(CompletableFuture<T> future) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
        while (!future.isDone() && System.nanoTime() < deadline) {
            Runnable task = scheduled.poll(25L, TimeUnit.MILLISECONDS);
            if (task != null) task.run();
        }
        return future.get(1, TimeUnit.SECONDS);
    }

    private final class FakeEconomy implements EconomyGateway {
        int charges;
        int credits;
        boolean creditAccepted = true;
        boolean throwOnCredit;

        @Override public boolean isAvailable() { return true; }
        @Override public String currencyName() { return "test"; }
        @Override public boolean withdraw(UUID actorId, long amount) {
            assertSame(primary, Thread.currentThread());
            charges++;
            return true;
        }
        @Override public boolean deposit(UUID actorId, long amount) {
            assertSame(primary, Thread.currentThread());
            credits++;
            if (throwOnCredit) throw new IllegalStateException("Synthetic Vault acknowledgement failure");
            return creditAccepted;
        }
    }

    private final class FakeRepository implements GuildRepository {
        final List<String> bankReasons = new ArrayList<String>();
        final List<String> lifecycle = new ArrayList<String>();
        final CountDownLatch saveStarted = new CountDownLatch(1);
        final CountDownLatch resumeSave = new CountDownLatch(1);
        final CountDownLatch bankStarted = new CountDownLatch(1);
        final CountDownLatch resumeBank = new CountDownLatch(1);
        final CountDownLatch experienceStarted = new CountDownLatch(1);
        volatile RuntimeException nextBankFailure;
        volatile boolean failNextExperience;
        volatile boolean blockSave;
        volatile boolean blockBank;
        volatile boolean closed;
        Guild saved;

        @Override public void open() { assertNotSame(primary, Thread.currentThread()); }
        @Override public List<Guild> loadAll() { return Collections.singletonList(stored.copy()); }
        @Override public Guild create(Guild guild) { throw new AssertionError("Unexpected create"); }
        @Override public void save(Guild guild) throws InterruptedException {
            assertNotSame(primary, Thread.currentThread());
            lifecycle.add("save");
            saveStarted.countDown();
            if (blockSave && !resumeSave.await(5, TimeUnit.SECONDS)) throw new AssertionError("Save did not resume");
            saved = guild.copy();
        }
        @Override public void rename(GuildId guildId, GuildName name) { throw new AssertionError("Unexpected rename"); }
        @Override public void delete(GuildId guildId) { throw new AssertionError("Unexpected delete"); }
        @Override public long applyBankChange(GuildId guildId, long amount, UUID actorId, String reason) throws InterruptedException {
            assertNotSame(primary, Thread.currentThread());
            bankReasons.add(reason);
            bankStarted.countDown();
            if (blockBank && !resumeBank.await(5, TimeUnit.SECONDS)) throw new AssertionError("Bank operation did not resume");
            RuntimeException failure = nextBankFailure;
            nextBankFailure = null;
            if (failure != null) throw failure;
            stored.setBankBalance(Math.addExact(stored.getBankBalance(), amount));
            return stored.getBankBalance();
        }
        @Override public Guild addExperience(GuildId guildId, Map<UUID, Long> contributions) {
            assertNotSame(primary, Thread.currentThread());
            lifecycle.add("experience");
            experienceStarted.countDown();
            if (failNextExperience) {
                failNextExperience = false;
                throw new IllegalStateException("Synthetic transient failure");
            }
            stored.addExperience(contributions.get(owner).longValue());
            return stored.copy();
        }
        @Override public void flush() { lifecycle.add("flush"); }
        @Override public void close() { lifecycle.add("close"); closed = true; }
    }
}

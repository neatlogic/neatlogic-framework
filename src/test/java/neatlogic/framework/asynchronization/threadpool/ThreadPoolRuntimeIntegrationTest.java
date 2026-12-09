package neatlogic.framework.asynchronization.threadpool;

import neatlogic.framework.asynchronization.thread.ModuleInitApplicationListener;
import neatlogic.framework.asynchronization.thread.NeatLogicThread;
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.batch.BatchRunner;
import neatlogic.framework.transaction.core.AfterTransactionJob;
import neatlogic.framework.transaction.core.EscapeTransactionJob;
import org.junit.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class ThreadPoolRuntimeIntegrationTest {

    /** 批处理与脱离事务和普通任务共用线程额度，满载时进入同一个等待队列。 */
    @Test(timeout = 12000)
    public void synchronousChildrenWaitForSharedCapacity() throws Exception {
        openModuleBarrier();
        var occupied = new CountDownLatch(8);
        var release = new CountDownLatch(1);
        var executed = new AtomicInteger();
        for (int i = 0; i < 8; i++) {
            CachedThreadPool.execute(task("test-shared-worker-" + i, () -> {
                occupied.countDown();
                await(release);
            }));
        }
        var batch = new FutureTask<>(() -> new BatchRunner<Integer>().execute(List.of(1), 1,
                (worker, index, value) -> executed.incrementAndGet(), "test-shared-batch"));
        var escape = new FutureTask<>(() -> new EscapeTransactionJob(executed::incrementAndGet).execute());
        Thread batchCaller = new Thread(batch);
        Thread escapeCaller = new Thread(escape);
        try {
            assertTrue(occupied.await(3, TimeUnit.SECONDS));
            batchCaller.start();
            escapeCaller.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (CachedThreadPool.getStatus().getMainQueueSize() < 2 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            var status = CachedThreadPool.getStatus();
            assertEquals(8, status.getMaxThreadCount());
            assertEquals(8, status.getMainActiveCount());
            assertEquals(8, status.getThreadList().size());
            assertEquals(2, status.getMainQueueSize());
            assertEquals(0, executed.get());
        } finally {
            release.countDown();
        }
        assertTrue(batch.get(3, TimeUnit.SECONDS).isSucceed());
        assertTrue(escape.get(3, TimeUnit.SECONDS).isSucceed());
        assertEquals(2, executed.get());
    }

    /** 测试 Spring 的实际同步回调路径，以及同一事务内任务的顺序。 */
    @Test(timeout = 12000)
    public void runsCommittedAndOrderedWork() throws Exception {
        openModuleBarrier();
        var events = new ArrayList<Integer>();
        var finished = new CountDownLatch(3);
        var rollbackOnly = new AtomicInteger();
        var job = new AfterTransactionJob<Integer>("test-ordered");
        TransactionSynchronizationManager.initSynchronization();
        try {
            TransactionSynchronizationPool.execute(task("test-commit", finished::countDown));
            TransactionSynchronizationPool.executeAfterRollback(task("test-rollback-only", rollbackOnly::incrementAndGet));
            for (int i = 1; i <= 2; i++) {
                int step = i;
                job.executeInOrder(task("test-step-" + step, () -> {
                    events.add(step);
                    finished.countDown();
                }));
            }
            assertEquals(3L, finished.getCount());
            TransactionSynchronizationUtils.triggerAfterCommit();
            TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_COMMITTED);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertTrue(finished.await(4, TimeUnit.SECONDS));
        assertEquals(List.of(1, 2), events);
        assertEquals(0, rollbackOnly.get());
    }

    /** 回滚时仅执行已注册的回滚回调。 */
    @Test(timeout = 8000)
    public void runsRollbackWithoutSubmittingCommitWork() throws Exception {
        var rolledBack = new CountDownLatch(1);
        var committed = new AtomicInteger();
        TransactionSynchronizationManager.initSynchronization();
        try {
            TransactionSynchronizationPool.execute(task("test-commit-only", committed::incrementAndGet));
            TransactionSynchronizationPool.executeAfterRollback(task("test-rollback", rolledBack::countDown));
            TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertTrue(rolledBack.await(4, TimeUnit.SECONDS));
        assertEquals(0, committed.get());
    }

    /** 验证客户端入口保留单线程定时执行并传递任务上下文。 */
    @Test(timeout = 8000)
    public void schedulesWithCapturedTenant() throws Exception {
        var completed = new CountDownLatch(1);
        var expectedTenant = new AtomicInteger();
        TenantContext.init("test-tenant");
        try {
            ScheduledThreadPool.execute(task("test-scheduled", () -> {
                if ("test-tenant".equals(TenantContext.get().getTenantUuid())) {
                    expectedTenant.incrementAndGet();
                }
                completed.countDown();
            }), 0);
        } finally {
            TenantContext.get().release();
        }
        assertTrue(completed.await(4, TimeUnit.SECONDS));
        assertEquals(1, expectedTenant.get());
    }

    /** 线程数低于上限且已有空闲线程时，连续提交仍复用一个工作线程。 */
    @Test(timeout = 8000)
    public void reusesIdleWorkerBeforeGrowing() throws Exception {
        var pool = workerPool(3);
        var firstThread = new AtomicReference<Thread>();
        var secondThread = new AtomicLong();
        var first = new CountDownLatch(1);
        var second = new CountDownLatch(1);
        try {
            pool.execute(task("test-first-worker", () -> {
                firstThread.set(Thread.currentThread());
                first.countDown();
            }));
            assertTrue(first.await(3, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (firstThread.get().getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(Thread.State.TIMED_WAITING, firstThread.get().getState());
            pool.execute(task("test-idle-worker", () -> {
                secondThread.set(Thread.currentThread().getId());
                second.countDown();
            }));
            assertTrue(second.await(3, TimeUnit.SECONDS));
            assertEquals(firstThread.get().getId(), secondThread.get());
            assertEquals(1, pool.getLargestPoolSize());
        } finally {
            pool.shutdown();
        }
    }

    /** 共享池满载时仍接收超过 256 个等待任务，释放一个线程后优先执行高优先级任务。 */
    @Test(timeout = 12000)
    public void preservesPriorityAndDoesNotRejectQueuedTasks() throws Exception {
        var release = new Semaphore(0);
        var occupied = new CountDownLatch(8);
        var highPriority = new CountDownLatch(1);
        var completed = new CountDownLatch(301);
        var executions = new AtomicInteger();
        var firstHighPriorityPosition = new AtomicInteger();
        try {
            for (int i = 0; i < 8; i++) {
                CachedThreadPool.execute(task("test-queue-worker", () -> {
                    occupied.countDown();
                    release.acquireUninterruptibly();
                }));
            }
            assertTrue(occupied.await(4, TimeUnit.SECONDS));
            for (int i = 0; i < 300; i++) {
                CachedThreadPool.execute(task("test-normal-priority", () -> {
                    executions.incrementAndGet();
                    completed.countDown();
                }));
            }
            NeatLogicThread urgent = task("test-high-priority", () -> {
                firstHighPriorityPosition.set(executions.incrementAndGet());
                completed.countDown();
                highPriority.countDown();
            });
            urgent.setPriority(1);
            CachedThreadPool.execute(urgent);
            assertEquals(301, CachedThreadPool.getStatus().getMainQueueSize());
            release.release();
            assertTrue(highPriority.await(3, TimeUnit.SECONDS));
            assertEquals(1, firstHighPriorityPosition.get());
        } finally {
            release.release(8);
        }
        assertTrue(completed.await(4, TimeUnit.SECONDS));
    }

    /** 满载后即使没有新的提交，唯一的线程也会继续处理已积压的任务。 */
    @Test(timeout = 8000)
    public void singleWorkerDrainsBacklogWithoutAnotherSubmission() throws Exception {
        var pool = workerPool(1);
        var executing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var done = new CountDownLatch(1);
        try {
            pool.execute(task("test-single-worker", () -> {
                executing.countDown();
                await(release);
            }));
            assertTrue(executing.await(3, TimeUnit.SECONDS));
            pool.execute(task("test-backlogged-task", done::countDown));
            assertFalse(done.await(100, TimeUnit.MILLISECONDS));
            pool.shutdown();
            release.countDown();
            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertTrue(pool.awaitTermination(3, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdown();
        }
    }

    /** 并发提交与空闲交接交错时，已接收任务全部执行，唤醒信号不传入业务代码。 */
    @Test(timeout = 12000)
    public void concurrentHandoffAndBacklogDoNotLoseTasksOrInterruptThem() throws Exception {
        var pool = workerPool(2);
        var start = new CountDownLatch(1);
        var completed = new CountDownLatch(1200);
        var interrupted = new AtomicInteger();
        List<FutureTask<Void>> producers = new ArrayList<>();
        try {
            for (int i = 0; i < 6; i++) {
                var producer = new FutureTask<Void>(() -> {
                    start.await();
                    for (int j = 0; j < 200; j++) {
                        pool.execute(task("test-concurrent-handoff", () -> {
                            if (Thread.currentThread().isInterrupted()) {
                                interrupted.incrementAndGet();
                            }
                            completed.countDown();
                        }));
                    }
                    return null;
                });
                producers.add(producer);
                new Thread(producer).start();
            }
            start.countDown();
            for (FutureTask<Void> producer : producers) {
                producer.get(4, TimeUnit.SECONDS);
            }
            assertTrue(completed.await(4, TimeUnit.SECONDS));
            assertEquals(0, interrupted.get());
            assertTrue(pool.getLargestPoolSize() <= 2);
        } finally {
            start.countDown();
            pool.shutdown();
        }
    }

    /** 构造独立的小线程池，校验交接队列和工作线程复用。 */
    private static ThreadPoolExecutor workerPool(int maximum) throws Exception {
        var type = Class.forName(CachedThreadPool.class.getName() + "$WorkerPool");
        var constructor = type.getDeclaredConstructor(int.class);
        constructor.setAccessible(true);
        var pool = (ThreadPoolExecutor) constructor.newInstance(maximum);
        assertTrue(pool.getQueue() instanceof SynchronousQueue);
        return pool;
    }

    /** 初始化测试使用的模块屏障，允许框架创建的子任务开始执行。 */
    private static void openModuleBarrier() {
        var phaser = ModuleInitApplicationListener.getModuleinitphaser();
        if (phaser.getPhase() == 0 && phaser.getRegisteredParties() == 0) {
            phaser.register();
            phaser.arrive();
        }
    }

    /** 构造通过公开入口投递的框架任务。 */
    private static NeatLogicThread task(String name, Runnable action) {
        NeatLogicThread thread = new NeatLogicThread(name) {
            @Override
            protected void execute() {
                action.run();
            }
        };
        thread.setNeedAwaitAdvance(false);
        return thread;
    }

    /** 等待测试放行。 */
    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}

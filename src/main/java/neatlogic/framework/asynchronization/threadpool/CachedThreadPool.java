/*
 *
 * Copyright (C) 2025  TechSure Co., Ltd.  All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the NeatLogic Sustainable Use License (NSUL), Version 4.x – 2025.
 * You may use this file only in compliance with the License.
 * See the LICENSE file distributed with this work for the full license text.
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *
 */

package neatlogic.framework.asynchronization.threadpool;

import neatlogic.framework.asynchronization.thread.NeatLogicThread;
import neatlogic.framework.asynchronization.threadpool.ThreadPoolCapacityProvider.Capacity;
import neatlogic.framework.dto.healthcheck.ThreadPoolVo;
import neatlogic.framework.dto.healthcheck.ThreadTaskVo;
import neatlogic.framework.dto.healthcheck.ThreadVo;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

public class CachedThreadPool {
    private static final Log logger = LogFactory.getLog(CachedThreadPool.class);
    private static final Map<Long, ThreadTaskVo> threadTaskMap = new ConcurrentHashMap<>();
    private static final Map<Long, ThreadVo> threadMap = new ConcurrentHashMap<>();
    private static final Map<String, Integer> runningNames = new ConcurrentHashMap<>();

    private static final Capacity BASE_CAPACITY = new Capacity(8);
    private static final WorkerPool mainThreadPool = new WorkerPool(BASE_CAPACITY.maxWorkers());
    private static final ThreadPoolCapacityProvider capacityProvider = loadCapacityProvider();
    private static Supplier<Capacity> capacityPolicy;

    static class NeatLogicThreadFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable r) {
            Thread thread = new Thread(r) {
                @Override
                public void run() {
                    try {
                        super.run();
                    } finally {
                        threadMap.remove(this.getId());
                    }
                }
            };
            threadMap.put(thread.getId(), new ThreadVo(thread.getId(), thread.getName()));
            return thread;
        }
    }

    /** 即时提交仍由 SynchronousQueue 交接，满载后的任务沿用独立优先队列。 */
    private static final class HandoffQueue extends SynchronousQueue<Runnable> {
        private final PriorityBlockingQueue<NeatLogicThread> backlog = new PriorityBlockingQueue<>();
        private final Set<Thread> handoffWaiters = new HashSet<>();

        /** 线程完成工作后优先领取积压任务，再等待新的即时交接。 */
        @Override
        public Runnable poll(long timeout, TimeUnit unit) throws InterruptedException {
            Thread worker = Thread.currentThread();
            synchronized (handoffWaiters) {
                Runnable next = backlog.poll();
                if (next != null) {
                    return next;
                }
                handoffWaiters.add(worker);
            }
            try {
                return super.poll(timeout, unit);
            } finally {
                synchronized (handoffWaiters) {
                    handoffWaiters.remove(worker);
                }
            }
        }

        /** 让执行器在优先队列清空前继续处理已接收的任务。 */
        @Override
        public boolean isEmpty() {
            return backlog.isEmpty();
        }

        /** 满载时按优先级接收任务，唤醒刚转入交接等待的线程重新检查积压。 */
        private void addToBacklog(NeatLogicThread task) {
            synchronized (handoffWaiters) {
                backlog.offer(task);
                handoffWaiters.forEach(Thread::interrupt);
            }
        }
    }

    /** 所有异步调用共享一个线程池，缩放只调整最大线程数。 */
    private static final class WorkerPool extends ThreadPoolExecutor {
        private final HandoffQueue queue;

        private WorkerPool(int workers) {
            this(workers, new HandoffQueue());
        }

        private WorkerPool(int workers, HandoffQueue queue) {
            super(0, workers, 60L, TimeUnit.SECONDS, queue, new NeatLogicThreadFactory());
            this.queue = queue;
            setRejectedExecutionHandler((task, executor) -> enqueue(task));
        }

        /** 协调关停与溢出入队，让已接收的任务在关停过程中继续执行。 */
        private synchronized void enqueue(Runnable task) {
            if (isShutdown()) {
                throw new RejectedExecutionException("共享线程池已停止接收任务");
            }
            queue.addToBacklog((NeatLogicThread) task);
            // 扩容竞争期间最后一个空闲线程可能正好退出，需要由本次提交重新启动线程。
            if (getPoolSize() == 0 && queue.backlog.remove(task)) {
                super.execute(task);
            }
        }

        /** 串行处理关停与满载入队。 */
        @Override
        public synchronized void shutdown() {
            super.shutdown();
        }

        @Override
        protected void beforeExecute(Thread worker, Runnable runnable) {
            super.beforeExecute(worker, runnable);
            NeatLogicThread task = (NeatLogicThread) runnable;
            task.setId(worker.getId());
            ThreadTaskVo threadVo = new ThreadTaskVo();
            threadVo.setId(worker.getId());
            threadVo.setName(task.getThreadName());
            threadVo.setPoolName("main");
            threadVo.setStartTime(new Date());
            threadVo.setPriority(task.getPriority());
            threadVo.setTenantUuid(task.getTenantUuid());
            threadTaskMap.put(worker.getId(), threadVo);
            if (StringUtils.isNotBlank(task.getThreadName())) {
                runningNames.merge(task.getThreadName(), 1, Integer::sum);
            }
        }

        @Override
        protected void afterExecute(Runnable runnable, Throwable failure) {
            super.afterExecute(runnable, failure);
            threadTaskMap.remove(Thread.currentThread().getId());
            NeatLogicThread task = (NeatLogicThread) runnable;
            if (StringUtils.isNotBlank(task.getThreadName())) {
                runningNames.computeIfPresent(task.getThreadName(), (name, count) -> {
                    if (count == 1) {
                        return null;
                    }
                    return count - 1;
                });
            }
            applyCapacity();
        }
    }

    public static void execute(NeatLogicThread command, CountDownLatch countDownLatch) {
        command.setCountDownLatch(countDownLatch);
        execute(command);
    }

    public static void execute(NeatLogicThread command, Semaphore lock) {
        command.setLock(lock);
        execute(command);
    }

    public static void execute(NeatLogicThread command) {
        String name = command.getThreadName();
        try {
            if (command.isUnique() && StringUtils.isNotBlank(name) && runningNames.containsKey(name)) {
                logger.warn(name + " is running");
            } else {
                applyCapacity();
                mainThreadPool.execute(command);
                return;
            }
        } catch (RejectedExecutionException ex) {
            logger.error(ex.getMessage(), ex);
        }
        CountDownLatch latch = command.getCountDownLatch();
        if (latch != null) {
            latch.countDown();
        }
    }

    /** 发现可选容量策略，装配异常时使用内置容量。 */
    private static ThreadPoolCapacityProvider loadCapacityProvider() {
        try {
            var providers = ServiceLoader.load(ThreadPoolCapacityProvider.class, CachedThreadPool.class.getClassLoader())
                    .stream().iterator();
            if (providers.hasNext()) {
                var provider = providers.next();
                if (providers.hasNext()) {
                    logger.warn("检测到多个线程池容量提供方，启用基础调度");
                } else {
                    return provider.get();
                }
            }
        } catch (ServiceConfigurationError | LinkageError | RuntimeException ex) {
            logger.warn("加载线程池容量提供方失败，启用基础调度", ex);
        }
        return null;
    }

    /** 配置重载后刷新共享池上限，原队列和在途任务继续保留。 */
    public static synchronized void refreshCapacity(Properties configuration) {
        if (capacityProvider != null) {
            capacityPolicy = null;
            try {
                capacityPolicy = capacityProvider.loadCapacity(configuration);
            } catch (ServiceConfigurationError | LinkageError | RuntimeException ex) {
                logger.warn("加载线程池容量策略失败，启用基础调度：" + ex.getClass().getName());
            }
            applyCapacity();
        }
    }

    /** 读取当前共享额度，策略异常时回退到内置容量。 */
    private static Capacity readCapacity() {
        if (capacityPolicy != null) {
            try {
                Capacity capacity = capacityPolicy.get();
                if (capacity != null) {
                    return capacity;
                }
            } catch (ServiceConfigurationError | LinkageError | RuntimeException ex) {
                capacityPolicy = null;
                logger.warn("读取线程池容量失败，启用基础调度：" + ex.getClass().getName());
            }
        }
        return BASE_CAPACITY;
    }

    /** 在同一个执行器上应用当前线程上限。 */
    private static synchronized void applyCapacity() {
        int workers = readCapacity().maxWorkers();
        if (workers != mainThreadPool.getMaximumPoolSize()) {
            mainThreadPool.setMaximumPoolSize(workers);
        }
    }

    /** 随框架根上下文关闭共享池，继续处理已入队任务。 */
    public static void shutdown() {
        mainThreadPool.shutdown();
    }

    public static ThreadPoolVo getStatus() {
        applyCapacity();
        ThreadPoolVo threadPoolVo = new ThreadPoolVo();
        threadPoolVo.setThreadTaskList(new ArrayList<>(threadTaskMap.values()));
        threadPoolVo.setThreadList(new ArrayList<>(threadMap.values()));
        threadPoolVo.setMaxThreadCount(mainThreadPool.getMaximumPoolSize());
        threadPoolVo.setMainPoolSize(mainThreadPool.getPoolSize());
        threadPoolVo.setMainActiveCount(mainThreadPool.getActiveCount());
        threadPoolVo.setMainQueueSize(mainThreadPool.queue.backlog.size());
        return threadPoolVo;
    }
}

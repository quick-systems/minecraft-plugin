package dev.xkotelek.quickshop.update;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public interface UpdateScheduler {

    void schedule(Runnable task, long initialDelayMillis, long periodMillis);

    void cancelAll();

    void shutdown();

    final class Daemon implements UpdateScheduler {
        private final ScheduledThreadPoolExecutor executor;
        private final List<ScheduledFuture<?>> futures = new ArrayList<>();

        public Daemon(String threadName) {
            executor = new ScheduledThreadPoolExecutor(1, runnable -> {
                Thread thread = new Thread(runnable, threadName);
                thread.setDaemon(true);
                thread.setPriority(Thread.MIN_PRIORITY);
                return thread;
            });
            executor.setRemoveOnCancelPolicy(true);
            executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        }

        @Override
        public synchronized void schedule(Runnable task, long initialDelayMillis, long periodMillis) {
            if (executor.isShutdown()) return;
            try {
                if (periodMillis > 0) {
                    futures.add(executor.scheduleWithFixedDelay(task, initialDelayMillis, periodMillis, TimeUnit.MILLISECONDS));
                } else {
                    futures.add(executor.schedule(task, initialDelayMillis, TimeUnit.MILLISECONDS));
                }
            } catch (RejectedExecutionException ignored) {
            }
        }

        @Override
        public synchronized void cancelAll() {
            for (ScheduledFuture<?> future : futures) future.cancel(false);
            futures.clear();
        }

        @Override
        public synchronized void shutdown() {
            cancelAll();
            executor.shutdownNow();
        }
    }
}

package dev.xkotelek.quickshop.util;

import dev.xkotelek.quickshop.update.UpdateChecker;
import dev.xkotelek.quickshop.update.UpdateHttp;
import dev.xkotelek.quickshop.update.UpdateScheduler;
import dev.xkotelek.quickshop.update.UpdateSettings;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateManagerTest {
    private static final long HOUR = 60L * 60L * 1000L;

    static final class Scheduled {
        final Runnable task;
        final long delay;
        final long period;

        Scheduled(Runnable task, long delay, long period) {
            this.task = task;
            this.delay = delay;
            this.period = period;
        }
    }

    static final class FakeScheduler implements UpdateScheduler {
        final List<Scheduled> tasks = new ArrayList<>();
        int cancels;
        boolean shutdown;

        @Override
        public void schedule(Runnable task, long initialDelayMillis, long periodMillis) {
            tasks.add(new Scheduled(task, initialDelayMillis, periodMillis));
        }

        @Override
        public void cancelAll() {
            cancels++;
            tasks.clear();
        }

        @Override
        public void shutdown() {
            shutdown = true;
            tasks.clear();
        }
    }

    static final class CountingHttp implements UpdateHttp {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public Response get(URL url, String accept, int maxBytes) {
            calls.incrementAndGet();
            return new Response(200, null, "{\"tag_name\":\"v1.6\"}".getBytes(StandardCharsets.UTF_8));
        }
    }

    private static Logger quietLogger() {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        return logger;
    }

    private final CountingHttp http = new CountingHttp();
    private final FakeScheduler scheduler = new FakeScheduler();
    private final UpdateManager manager = new UpdateManager(new UpdateChecker("1.6", http, quietLogger(), null), scheduler, quietLogger());

    @Test
    void startChecksRightAwayThenEveryInterval() {
        manager.start(UpdateSettings.DEFAULTS);
        assertEquals(2, scheduler.tasks.size());
        assertEquals(0, scheduler.tasks.get(0).delay);
        assertEquals(0, scheduler.tasks.get(0).period);
        assertEquals(24 * HOUR, scheduler.tasks.get(1).delay);
        assertEquals(24 * HOUR, scheduler.tasks.get(1).period);
        assertEquals(0, http.calls.get());
        scheduler.tasks.get(0).task.run();
        assertEquals(1, http.calls.get());
    }

    @Test
    void zeroHoursChecksOnlyAtStartup() {
        manager.start(new UpdateSettings(true, 0, false));
        assertEquals(1, scheduler.tasks.size());
        assertEquals(0, scheduler.tasks.get(0).period);
    }

    @Test
    void aTinyIntervalIsClampedToOneHour() {
        manager.start(new UpdateSettings(true, 0.001, false));
        assertEquals(HOUR, scheduler.tasks.get(1).period);
    }

    @Test
    void disabledSchedulesNothingAndMakesNoRequest() {
        manager.start(new UpdateSettings(false, 24, true));
        assertTrue(scheduler.tasks.isEmpty());
        manager.runCheck();
        assertEquals(0, http.calls.get());
    }

    @Test
    void reloadReschedulesWithoutRepeatingTheStartupCheck() {
        manager.start(UpdateSettings.DEFAULTS);
        manager.reload(new UpdateSettings(true, 6, false));
        assertEquals(1, scheduler.tasks.size());
        assertEquals(6 * HOUR, scheduler.tasks.get(0).delay);
        assertEquals(6 * HOUR, scheduler.tasks.get(0).period);

        manager.reload(new UpdateSettings(false, 6, false));
        assertTrue(scheduler.tasks.isEmpty());
        manager.runCheck();
        assertEquals(0, http.calls.get());
    }

    @Test
    void enablingOnReloadRunsTheFirstCheck() {
        manager.start(new UpdateSettings(false, 24, false));
        manager.reload(UpdateSettings.DEFAULTS);
        assertEquals(2, scheduler.tasks.size());
        assertEquals(0, scheduler.tasks.get(0).delay);
    }

    @Test
    void stopShutsTheSchedulerDown() {
        manager.start(UpdateSettings.DEFAULTS);
        manager.stop();
        assertTrue(scheduler.shutdown);
        manager.runCheck();
        assertEquals(0, http.calls.get());
    }

    @Test
    void aCrashingCheckNeverEscapes() {
        UpdateHttp exploding = (url, accept, max) -> {
            throw new OutOfMemoryError("boom");
        };
        UpdateManager crashing = new UpdateManager(new UpdateChecker("1.6", exploding, quietLogger(), null), scheduler, quietLogger());
        crashing.start(UpdateSettings.DEFAULTS);
        crashing.runCheck();
    }

    @Test
    void theDaemonSchedulerRunsOffTheCallingThread() throws Exception {
        UpdateScheduler.Daemon daemon = new UpdateScheduler.Daemon("quickshop-update-check-test");
        CountDownLatch ran = new CountDownLatch(1);
        Thread caller = Thread.currentThread();
        AtomicInteger offThread = new AtomicInteger();
        try {
            daemon.schedule(() -> {
                if (Thread.currentThread() != caller && Thread.currentThread().isDaemon()) offThread.incrementAndGet();
                ran.countDown();
            }, 0, 0);
            assertTrue(ran.await(5, TimeUnit.SECONDS));
            assertEquals(1, offThread.get());
        } finally {
            daemon.shutdown();
        }
        daemon.schedule(() -> {
        }, 0, 0);
    }

    @Test
    void updateCodeNeverMessagesPlayers() throws IOException {
        List<Path> sources = new ArrayList<>();
        sources.add(Paths.get("src/main/java/dev/xkotelek/quickshop/util/UpdateManager.java"));
        try (Stream<Path> files = Files.list(Paths.get("src/main/java/dev/xkotelek/quickshop/update"))) {
            sources.addAll(files.filter(path -> path.toString().endsWith(".java")).collect(Collectors.toList()));
        }
        assertTrue(sources.size() > 5);
        for (Path source : sources) {
            String code = new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
            for (String forbidden : new String[]{"getOnlinePlayers", "broadcast", "sendMessage", "org.bukkit.Bukkit;", "org.bukkit.entity", "BukkitRunnable"}) {
                assertFalse(code.contains(forbidden), source + " uses " + forbidden);
            }
        }
    }
}

package dev.xkotelek.quickshop.scheduler;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FoliaTaskSchedulerTest {
    private final List<String> calls = new ArrayList<>();
    private final List<Runnable> pending = new ArrayList<>();
    private Plugin plugin;
    private Server server;
    private ScheduledTask task;
    private boolean globalThread;
    private boolean ownsPlayer;
    private boolean playerRetired;
    private List<Player> online = new ArrayList<>();
    private final List<String> received = new ArrayList<>();

    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(FoliaTaskSchedulerTest.class.getClassLoader(), new Class<?>[]{type}, handler);
    }

    @SuppressWarnings("unchecked")
    private void queue(Object work) {
        if (work instanceof Runnable) {
            pending.add((Runnable) work);
        } else {
            pending.add(() -> ((Consumer<ScheduledTask>) work).accept(task));
        }
    }

    private InvocationHandler recording(String prefix) {
        return (proxy, method, args) -> {
            assertSame(plugin, args[0]);
            List<Object> rest = new ArrayList<>();
            for (int i = 1; i < args.length; i++) {
                if (args[i] instanceof Runnable || args[i] instanceof Consumer) {
                    queue(args[i]);
                } else {
                    rest.add(args[i]);
                }
            }
            calls.add(prefix + "." + method.getName() + rest);
            if (prefix.equals("entity") && playerRetired) return null;
            return method.getReturnType() == ScheduledTask.class ? task : null;
        };
    }

    @BeforeEach
    void setUp() {
        task = fake(ScheduledTask.class, (proxy, method, args) -> {
            calls.add("task." + method.getName());
            return null;
        });
        GlobalRegionScheduler global = fake(GlobalRegionScheduler.class, recording("global"));
        AsyncScheduler async = fake(AsyncScheduler.class, recording("async"));
        server = fake(Server.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getGlobalRegionScheduler":
                    return global;
                case "getAsyncScheduler":
                    return async;
                case "isGlobalTickThread":
                    return globalThread;
                case "isOwnedByCurrentRegion":
                    return ownsPlayer;
                case "getOnlinePlayers":
                    return online;
                case "getConsoleSender":
                    return fake(ConsoleCommandSender.class, (p, m, a) -> {
                        if (m.getName().equals("sendMessage")) received.add("console: " + a[0]);
                        return null;
                    });
                default:
                    throw new UnsupportedOperationException(method.getName());
            }
        });
        plugin = fake(Plugin.class, (proxy, method, args) -> {
            if (method.getName().equals("getServer")) return server;
            throw new UnsupportedOperationException(method.getName());
        });
    }

    private Player player() {
        EntityScheduler entity = fake(EntityScheduler.class, recording("entity"));
        return fake(Player.class, (proxy, method, args) -> {
            if (method.getName().equals("getScheduler")) return entity;
            throw new UnsupportedOperationException(method.getName());
        });
    }

    private Player player(String name, boolean seesBroadcasts) {
        EntityScheduler entity = fake(EntityScheduler.class, recording("entity"));
        return fake(Player.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getScheduler":
                    return entity;
                case "hasPermission":
                    assertEquals(Server.BROADCAST_CHANNEL_USERS, args[0]);
                    return seesBroadcasts;
                case "sendMessage":
                    received.add(name + ": " + args[0]);
                    return null;
                default:
                    throw new UnsupportedOperationException(method.getName());
            }
        });
    }

    private int runPending() {
        List<Runnable> now = new ArrayList<>(pending);
        pending.clear();
        now.forEach(Runnable::run);
        return now.size();
    }

    @Test
    void consoleWorkRunsOnTheGlobalRegionAndPollingOnTheAsyncScheduler() {
        FoliaTaskScheduler scheduler = new FoliaTaskScheduler(plugin);
        int[] ran = {0};
        scheduler.runGlobal(() -> ran[0]++);
        scheduler.runAsync(() -> ran[0]++);
        TaskScheduler.Task timer = scheduler.runAsyncTimer(() -> ran[0]++, 20L, 100L);
        assertEquals(3, runPending());
        assertEquals(3, ran[0]);
        timer.cancel();
        scheduler.cancelAll();
        assertEquals(Arrays.asList(
                "global.execute[]",
                "async.runNow[]",
                "async.runAtFixedRate[1000, 5000, " + TimeUnit.MILLISECONDS + "]",
                "task.cancel",
                "global.cancelTasks[]",
                "async.cancelTasks[]"), calls);
    }

    @Test
    void aPlayerTaskRunsOnThePlayersRegion() {
        FoliaTaskScheduler scheduler = new FoliaTaskScheduler(plugin);
        boolean[] ran = {false};
        scheduler.runFor(player(), () -> ran[0] = true);
        assertFalse(ran[0]);
        assertEquals(Arrays.asList("entity.run[null]"), calls);
        runPending();
        assertTrue(ran[0]);
    }

    @Test
    void aPlayerTaskRunsAtOnceOnTheRegionThatOwnsThePlayer() {
        FoliaTaskScheduler scheduler = new FoliaTaskScheduler(plugin);
        ownsPlayer = true;
        boolean[] ran = {false};
        scheduler.runFor(player(), () -> ran[0] = true);
        assertTrue(ran[0]);
        assertTrue(calls.isEmpty());
    }

    @Test
    void aPlayerWhoLeftDropsTheTask() {
        FoliaTaskScheduler scheduler = new FoliaTaskScheduler(plugin);
        playerRetired = true;
        scheduler.runFor(player(), () -> {
            throw new AssertionError("ran for a player who left");
        });
        assertEquals(Arrays.asList("entity.run[null]"), calls);
    }

    @Test
    void theConsoleIsServedFromTheGlobalRegion() {
        FoliaTaskScheduler scheduler = new FoliaTaskScheduler(plugin);
        CommandSender console = fake(ConsoleCommandSender.class, (proxy, method, args) -> null);
        boolean[] ran = {false};
        scheduler.runFor(console, () -> ran[0] = true);
        assertFalse(ran[0]);
        assertEquals(Arrays.asList("global.execute[]"), calls);
        runPending();
        assertTrue(ran[0]);

        calls.clear();
        ran[0] = false;
        globalThread = true;
        scheduler.runFor(console, () -> ran[0] = true);
        assertTrue(ran[0]);
        assertTrue(calls.isEmpty());
    }

    @Test
    void aBroadcastReachesEveryPlayerAllowedToSeeItOnTheirOwnRegion() {
        FoliaTaskScheduler scheduler = new FoliaTaskScheduler(plugin);
        online = Arrays.asList(player("Alex", true), player("Sam", false), player("Kim", true));
        scheduler.broadcast(Arrays.asList("PLAYER Alex BOUGHT", "  VIP"));

        assertEquals(Arrays.asList("console: PLAYER Alex BOUGHT", "console:   VIP"), received);
        assertEquals(Arrays.asList("entity.run[null]", "entity.run[null]", "entity.run[null]"), calls);
        assertEquals(3, runPending());
        assertEquals(Arrays.asList("console: PLAYER Alex BOUGHT", "console:   VIP",
                "Alex: PLAYER Alex BOUGHT", "Alex:   VIP", "Kim: PLAYER Alex BOUGHT", "Kim:   VIP"), received);
    }

    @Test
    void aBroadcastWithNobodyOnlineOnlyReachesTheConsole() {
        FoliaTaskScheduler scheduler = new FoliaTaskScheduler(plugin);
        scheduler.broadcast(Arrays.asList("PLAYER Alex BOUGHT"));
        assertEquals(Arrays.asList("console: PLAYER Alex BOUGHT"), received);
        assertTrue(calls.isEmpty());
    }

    @Test
    void theBukkitModuleLoadsThisClassByTheNameItExpects() throws Exception {
        assertEquals(TaskSchedulers.FOLIA_SCHEDULER, FoliaTaskScheduler.class.getName());
        assertTrue(TaskScheduler.class.isAssignableFrom(Class.forName(TaskSchedulers.FOLIA_SCHEDULER)));
        FoliaTaskScheduler.class.getConstructor(Plugin.class);
    }
}

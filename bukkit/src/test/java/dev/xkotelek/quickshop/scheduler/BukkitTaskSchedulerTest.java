package dev.xkotelek.quickshop.scheduler;

import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BukkitTaskSchedulerTest {
    private final List<String> calls = new ArrayList<>();
    private final List<Runnable> tasks = new ArrayList<>();
    private boolean primaryThread;
    private Plugin plugin;

    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private BukkitTaskScheduler scheduler() {
        BukkitTask task = fake(BukkitTask.class, (proxy, method, args) -> {
            calls.add("task." + method.getName());
            return null;
        });
        BukkitScheduler bukkit = fake(BukkitScheduler.class, (proxy, method, args) -> {
            assertSame(plugin, args[0]);
            List<Object> rest = new ArrayList<>(Arrays.asList(args).subList(1, args.length));
            if (!rest.isEmpty() && rest.get(0) instanceof Runnable) tasks.add((Runnable) rest.remove(0));
            calls.add(method.getName() + rest);
            return method.getReturnType() == BukkitTask.class ? task : null;
        });
        Server server = fake(Server.class, (proxy, method, args) -> {
            if (method.getName().equals("getScheduler")) return bukkit;
            if (method.getName().equals("isPrimaryThread")) return primaryThread;
            if (method.getName().equals("broadcastMessage")) {
                calls.add("broadcastMessage[" + args[0] + "]");
                return 1;
            }
            throw new UnsupportedOperationException(method.getName());
        });
        plugin = fake(Plugin.class, (proxy, method, args) -> {
            if (method.getName().equals("getServer")) return server;
            throw new UnsupportedOperationException(method.getName());
        });
        return new BukkitTaskScheduler(plugin);
    }

    @Test
    void everyCallGoesToTheBukkitScheduler() {
        BukkitTaskScheduler scheduler = scheduler();
        scheduler.runGlobal(() -> { });
        scheduler.runAsync(() -> { });
        TaskScheduler.Task timer = scheduler.runAsyncTimer(() -> { }, 20L, 100L);
        timer.cancel();
        scheduler.cancelAll();
        assertEquals(Arrays.asList("runTask[]", "runTaskAsynchronously[]", "runTaskTimerAsynchronously[20, 100]", "task.cancel", "cancelTasks[]"), calls);
        assertEquals(3, tasks.size());
    }

    @Test
    void aSenderTaskRunsAtOnceOnTheMainThreadAndOnTheNextTickOtherwise() {
        BukkitTaskScheduler scheduler = scheduler();
        CommandSender sender = fake(CommandSender.class, (proxy, method, args) -> null);
        boolean[] ran = {false};

        primaryThread = true;
        scheduler.runFor(sender, () -> ran[0] = true);
        assertTrue(ran[0]);
        assertTrue(calls.isEmpty());

        ran[0] = false;
        primaryThread = false;
        scheduler.runFor(sender, () -> ran[0] = true);
        assertFalse(ran[0]);
        assertEquals(Arrays.asList("runTask[]"), calls);
        tasks.get(0).run();
        assertTrue(ran[0]);
    }

    @Test
    void aGlobalTaskFromTheMainThreadWaitsForTheNextTick() {
        BukkitTaskScheduler scheduler = scheduler();
        boolean[] ran = {false};

        primaryThread = true;
        scheduler.runGlobal(() -> ran[0] = true);
        assertFalse(ran[0]);
        assertEquals(Arrays.asList("runTaskLater[1]"), calls);
        tasks.get(0).run();
        assertTrue(ran[0]);

        calls.clear();
        primaryThread = false;
        scheduler.runGlobal(() -> { });
        assertEquals(Arrays.asList("runTask[]"), calls);
    }

    @Test
    void aBroadcastGoesToBukkitBroadcastMessageLineByLine() {
        BukkitTaskScheduler scheduler = scheduler();
        scheduler.broadcast(Arrays.asList("PLAYER Alex BOUGHT", "", "  VIP"));
        assertEquals(Arrays.asList("broadcastMessage[PLAYER Alex BOUGHT]", "broadcastMessage[]", "broadcastMessage[  VIP]"), calls);
    }

    @Test
    void outsideFoliaTheBukkitSchedulerIsUsed() {
        assertFalse(TaskSchedulers.isFolia());
        scheduler();
        assertTrue(TaskSchedulers.create(plugin) instanceof BukkitTaskScheduler);
        assertTrue(TaskSchedulers.hasClass(TaskSchedulers.class.getName()));
        assertFalse(TaskSchedulers.hasClass("io.papermc.paper.threadedregions.DoesNotExist"));
    }
}

package dev.xkotelek.quickshop.velocity;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.Scheduler;
import dev.xkotelek.quickshop.delivery.ClaimResult;
import dev.xkotelek.quickshop.delivery.DeliveryEngine;
import dev.xkotelek.quickshop.delivery.DeliveryJournal;
import dev.xkotelek.quickshop.delivery.OrderPage;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityHostTest {
    @TempDir
    Path dataDirectory;

    private final Map<String, Player> players = new ConcurrentHashMap<>();
    private final Map<String, List<Component>> received = new ConcurrentHashMap<>();
    private final List<String> executed = new CopyOnWriteArrayList<>();
    private final List<String> threads = new CopyOnWriteArrayList<>();
    private final List<String> unknownCommands = new CopyOnWriteArrayList<>();
    private VelocityHost host;

    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(VelocityHostTest.class.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private InvocationHandler audience(String name) {
        return (proxy, method, args) -> {
            if (method.getName().equals("sendMessage") && args.length == 1 && args[0] instanceof Component) {
                received.computeIfAbsent(name, key -> new CopyOnWriteArrayList<>()).add((Component) args[0]);
                return null;
            }
            if (method.getName().equals("hashCode")) return name.hashCode();
            if (method.getName().equals("equals")) return proxy == args[0];
            throw new UnsupportedOperationException(method.getName());
        };
    }

    private void join(String name) {
        players.put(name.toLowerCase(), fake(Player.class, audience(name)));
    }

    private ProxyServer proxy() {
        ConsoleCommandSource console = fake(ConsoleCommandSource.class, audience("console"));
        CommandManager commands = fake(CommandManager.class, (proxy, method, args) -> {
            if (!method.getName().equals("executeAsync")) throw new UnsupportedOperationException(method.getName());
            String command = (String) args[1];
            executed.add(command);
            threads.add(Thread.currentThread().getName());
            if (command.startsWith("crash")) return CompletableFuture.failedFuture(new IllegalArgumentException("boom"));
            return CompletableFuture.completedFuture(!unknownCommands.contains(command));
        });
        Scheduler scheduler = fake(Scheduler.class, (proxy, method, args) -> {
            if (!method.getName().equals("buildTask")) throw new UnsupportedOperationException(method.getName());
            Runnable task = (Runnable) args[1];
            return fake(Scheduler.TaskBuilder.class, (builder, call, values) -> {
                if (call.getName().equals("schedule")) {
                    new Thread(task, "velocity-async").start();
                    return null;
                }
                return builder;
            });
        });
        return fake(ProxyServer.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getPlayer":
                    return Optional.ofNullable(players.get(((String) args[0]).toLowerCase()));
                case "getAllPlayers":
                    return new ArrayList<>(players.values());
                case "getConsoleCommandSource":
                    return console;
                case "getCommandManager":
                    return commands;
                case "getScheduler":
                    return scheduler;
                default:
                    throw new UnsupportedOperationException(method.getName());
            }
        });
    }

    private VelocityHost host(String config) {
        host = new VelocityHost(proxy(), this, NOPLogger.NOP_LOGGER);
        host.configure(VelocityConfig.parse(config));
        return host;
    }

    @AfterEach
    void stop() {
        if (host != null) host.shutdown();
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    @Test
    void onlineMeansConnectedToAnyServerOfTheNetwork() {
        VelocityHost host = host("");
        join("Steve");
        assertTrue(host.isOnline("steve"));
        assertFalse(host.isOnline("Alex"));
    }

    @Test
    void commandsRunOnTheProxyConsole() {
        VelocityHost host = host("");
        unknownCommands.add("give Steve diamond");
        assertTrue(host.dispatch("lpv user Steve parent add vip"));
        assertFalse(host.dispatch("give Steve diamond"));
        assertThrows(IllegalStateException.class, () -> host.dispatch("crash now"));
        assertEquals(List.of("lpv user Steve parent add vip", "give Steve diamond", "crash now"), executed);
    }

    @Test
    void aBroadcastReachesEveryPlayerAndTheConsoleWithColours() {
        VelocityHost host = host("boughtMessage: ['&d%player% bought &a%item%', '']\n");
        join("Steve");
        join("Alex");
        host.announce("Steve", "§cVIP", true);
        for (String name : new String[]{"Steve", "Alex", "console"}) {
            List<Component> lines = received.get(name);
            assertEquals(2, lines.size(), name);
            assertEquals("Steve bought VIP", plain(lines.get(0)));
            assertEquals("", plain(lines.get(1)));
        }
        Component first = received.get("Alex").get(0);
        assertEquals(NamedTextColor.LIGHT_PURPLE, first.children().isEmpty() ? first.color() : first.children().get(0).color());
    }

    @Test
    void withoutBroadcastOnlyTheBuyerGetsTheMessage() {
        VelocityHost host = host("boughtMessage: ['thanks %player%']\n");
        join("Steve");
        join("Alex");
        host.announce("Steve", "VIP", false);
        assertEquals("thanks Steve", plain(received.get("Steve").get(0)));
        assertFalse(received.containsKey("Alex"));
        assertFalse(received.containsKey("console"));

        received.clear();
        host.announce("Notch", "VIP", false);
        assertTrue(received.isEmpty());
    }

    @Test
    void deliveryTasksRunOneAfterAnotherOnTheirOwnThread() throws Exception {
        VelocityHost host = host("");
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(50);
        for (int i = 0; i < 50; i++) {
            int n = i;
            host.runMain(() -> {
                order.add(n);
                threads.add(Thread.currentThread().getName());
                done.countDown();
            });
        }
        assertTrue(done.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 50; i++) assertEquals(i, order.get(i));
        assertTrue(threads.stream().allMatch("quickshop-delivery"::equals));
        host.shutdown();
        assertThrows(IllegalStateException.class, () -> host.runMain(() -> { }));
        assertThrows(IllegalStateException.class, () -> host.runAsync(() -> { }));
    }

    @Test
    void anOrderIsClaimedRunAndAnnouncedOnTheProxy() throws Exception {
        VelocityHost host = host("boughtMessage: ['%player% bought %item%']\nbroadcastBoughtMessage: true\n");
        join("Steve");
        List<String> claims = new CopyOnWriteArrayList<>();
        DeliveryEngine.Api api = new DeliveryEngine.Api() {
            @Override
            public OrderPage fetch(String cursor) throws Exception {
                JsonArray actions = new JsonArray();
                for (String command : new String[]{"lpv user {player} parent add vip", "alert {player} is VIP"}) {
                    JsonObject action = new JsonObject();
                    action.addProperty("type", "command");
                    action.addProperty("command", command);
                    actions.add(action);
                }
                JsonObject order = new JsonObject();
                order.addProperty("id", "order_1");
                order.addProperty("nickname", "Steve");
                order.addProperty("product", "VIP");
                order.addProperty("server", "");
                order.addProperty("actions", actions.toString());
                JsonArray orders = new JsonArray();
                if (claims.isEmpty()) orders.add(order);
                JsonObject page = new JsonObject();
                page.addProperty("error", false);
                page.add("next_cursor", JsonNull.INSTANCE);
                page.add("orders", orders);
                return OrderPage.parse(200, page.toString());
            }

            @Override
            public ClaimResult claim(String orderId) throws Exception {
                claims.add(orderId);
                return ClaimResult.parse(200, "{\"error\":false,\"claimed\":true}");
            }
        };
        DeliveryJournal journal = new DeliveryJournal(dataDirectory.resolve("delivery-journal.json").toFile());
        journal.load();
        DeliveryEngine engine = new DeliveryEngine(api, host, journal, new DeliveryEngine.Settings("", true, true));
        assertTrue(engine.poll());

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while ((received.get("console") == null || !journal.entries().isEmpty()) && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(List.of("order_1"), claims);
        assertEquals(List.of("lpv user Steve parent add vip", "alert Steve is VIP"), executed);
        assertTrue(threads.stream().allMatch("quickshop-delivery"::equals), threads.toString());
        assertEquals("Steve bought VIP", plain(received.get("Steve").get(0)));
        assertTrue(journal.entries().isEmpty());
        engine.stop(1000);
    }
}

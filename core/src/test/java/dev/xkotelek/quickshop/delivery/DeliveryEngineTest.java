package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeliveryEngineTest {
    @TempDir
    Path dir;

    private int journals;

    private DeliveryJournal journal() throws IOException {
        DeliveryJournal journal = new DeliveryJournal(dir.resolve("journal-" + (journals++) + ".json").toFile());
        journal.load();
        return journal;
    }

    private DeliveryEngine engine(DeliveryEngine.Api api, FakeHost host, DeliveryJournal journal, boolean deliverToOffline) {
        return new DeliveryEngine(api, host, journal, new DeliveryEngine.Settings("", deliverToOffline, true));
    }

    private DeliveryEngine engine(DeliveryEngine.Api api, FakeHost host) throws IOException {
        return engine(api, host, journal(), true);
    }

    private static long count(FakeHost host, String needle) {
        return host.warnings.stream().filter(w -> w.contains(needle)).count();
    }

    @Test
    void twoBackendsPollingTheSameOrderDispatchItOnce() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "lp user {player} parent add vip"));
        FakeHost first = new FakeHost();
        FakeHost second = new FakeHost();
        DeliveryEngine a = engine(shop, first);
        DeliveryEngine b = engine(shop, second);

        assertTrue(a.poll());
        assertTrue(b.poll());
        first.runMain();
        second.runMain();
        first.drain();
        second.drain();

        assertEquals(2, shop.claims.get());
        assertEquals(Collections.singletonList("lp user Steve parent add vip"), first.dispatched);
        assertEquals(Collections.emptyList(), second.dispatched);
        assertEquals(1, first.announced.size());
        assertEquals(0, second.announced.size());
    }

    @Test
    void theSuccessBodyOfAnOlderQuickshopDeliversTheOrderOnceAndWarnsOnce() throws IOException {
        FakeShop shop = new FakeShop()
                .add(FakeShop.order("order_1", "Steve", "give {player} diamond"))
                .add(FakeShop.order("order_2", "Alex", "give {player} gold"));
        shop.legacyComplete = true;
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(shop, host);
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Arrays.asList("give Steve diamond", "give Alex gold"), host.dispatched);
        assertEquals(0, count(host, "was not claimed"));
        assertEquals(1, count(host, "runs an older version"));
    }

    @Test
    void anOverlappingPollIsSkippedWhileOneIsRunning() throws Exception {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger fetches = new AtomicInteger();
        DeliveryEngine.Api slow = new DeliveryEngine.Api() {
            @Override
            public OrderPage fetch(String cursor) throws Exception {
                fetches.incrementAndGet();
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return shop.fetch(cursor);
            }

            @Override
            public ClaimResult claim(String orderId) {
                return shop.claim(orderId);
            }
        };
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(slow, host);
        AtomicBoolean firstRan = new AtomicBoolean();
        Thread thread = new Thread(() -> firstRan.set(engine.poll()));
        thread.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        assertFalse(engine.poll());
        assertFalse(engine.poll());
        assertEquals(1, fetches.get());

        release.countDown();
        thread.join(5000);
        assertTrue(firstRan.get());
        assertTrue(engine.isPolling());
        assertFalse(engine.poll());

        host.runMain();
        assertFalse(engine.isPolling());
        assertTrue(engine.isInFlight("order_1"));

        assertTrue(engine.poll());
        assertEquals(0, host.main.size());
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(1, shop.claims.get());
    }

    @Test
    void aStaleFetchOfAnInFlightOrderNeverClaimsItTwice() throws IOException {
        JsonObject order = FakeShop.order("order_1", "Steve", "give {player} diamond");
        FakeShop shop = new FakeShop().add(order);
        AtomicInteger claims = new AtomicInteger();
        DeliveryEngine.Api api = new DeliveryEngine.Api() {
            @Override
            public OrderPage fetch(String cursor) {
                return new OrderPage(Collections.singletonList(order.deepCopy()), null);
            }

            @Override
            public ClaimResult claim(String orderId) {
                claims.incrementAndGet();
                return shop.claim(orderId);
            }
        };
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(api, host);
        engine.poll();
        host.runMain();
        engine.poll();
        host.runMain();
        host.drain();
        assertEquals(1, claims.get());
        engine.poll();
        host.drain();
        assertEquals(2, claims.get(), "a list read after the delivery is settled by quickshop's answer to the claim");
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
    }

    @Test
    void everyCommandOfAMultiCommandOrderRunsInOrderAndFailuresDoNotStopTheRest() throws IOException {
        FakeShop shop = new FakeShop()
                .add(FakeShop.order("order_1", "Steve", "give {player} diamond 64", "broken {player}", "explode {player}", "lp user {player} parent add vip"))
                .add(FakeShop.order("order_2", "Alex", "give {{player}} apple", "eco give %player% 10"));
        FakeHost host = new FakeHost();
        host.failing.add("broken Steve");
        host.throwing.add("explode Steve");
        DeliveryEngine engine = engine(shop, host);
        engine.poll();
        host.drain();
        assertEquals(Arrays.asList(
                "give Steve diamond 64", "broken Steve", "lp user Steve parent add vip",
                "give Alex apple", "eco give Alex 10"), host.dispatched);
        assertEquals(1, count(host, "Command 2/4 of order order_1 failed"));
        assertEquals(1, count(host, "Command 3/4 of order order_1 threw"));
        assertEquals(Collections.singletonList("Alex:Rank"), host.announced, "an order with a failed command is not announced");
    }

    @Test
    void aMalformedOrderDoesNotAbortTheBatch() throws IOException {
        JsonObject bad = FakeShop.order("order_bad", "Steve");
        bad.add("actions", new JsonPrimitive("{oops"));
        JsonObject typed = FakeShop.order("order_typed", "Steve");
        typed.add("actions", new com.google.gson.JsonArray());
        FakeShop shop = new FakeShop().add(bad).add(typed).add(FakeShop.order("order_ok", "Alex", "say {player}"));
        FakeHost host = new FakeHost();
        engine(shop, host).poll();
        host.drain();
        assertEquals(Collections.singletonList("say Alex"), host.dispatched);
        assertEquals(Collections.singletonList("order_ok"), shop.claimed);
    }

    @Test
    void anInvalidOrMissingNicknameIsNeverClaimedNorDispatchedAndIsLoggedOnce() throws IOException {
        FakeShop shop = new FakeShop()
                .add(FakeShop.order("order_space", "unknown player", "op {player}"))
                .add(FakeShop.order("order_empty", "", "op {player}"))
                .add(FakeShop.order("order_selector", "@a", "op {player}"))
                .add(FakeShop.order("order_args", "x 64", "give {player} diamond"));
        JsonObject missing = FakeShop.order("order_missing", "x", "op {player}");
        missing.remove("nickname");
        shop.add(missing);
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(shop, host);
        for (int i = 0; i < 3; i++) {
            engine.poll();
            host.drain();
        }
        assertEquals(0, shop.claims.get());
        assertEquals(Collections.emptyList(), host.dispatched);
        for (String id : new String[]{"order_space", "order_empty", "order_selector", "order_args", "order_missing"}) {
            assertEquals(1, count(host, "Order " + id + " has an invalid or missing nickname"), id);
        }
    }

    @Test
    void aClaimedOrderIsJournaledBeforeDispatchAndReplayedAfterACrash() throws IOException {
        File file = dir.resolve("crash-journal.json").toFile();
        DeliveryJournal journal = new DeliveryJournal(file);
        journal.load();
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond", "lp user {player} parent add vip"));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(shop, host, journal, true);
        engine.poll();
        host.runMain();
        host.runAsync();
        String written = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        assertTrue(written.contains("order_1"));
        assertTrue(written.contains("give Steve diamond"));
        assertEquals(Collections.emptyList(), host.dispatched);

        host.main.clear();
        assertTrue(shop.delivered.get("order_1"));

        DeliveryJournal reopened = new DeliveryJournal(file);
        reopened.load();
        FakeHost restarted = new FakeHost();
        DeliveryEngine next = engine(shop, restarted, reopened, true);
        assertEquals(0, next.replayJournal());
        assertEquals(Collections.emptyList(), restarted.dispatched);
        restarted.drain();
        assertEquals(Arrays.asList("give Steve diamond", "lp user Steve parent add vip"), restarted.dispatched);
        assertEquals(1, restarted.infos.stream().filter(m -> m.contains("order_1")).count());

        DeliveryJournal after = new DeliveryJournal(file);
        after.load();
        assertEquals(0, after.size());
        assertEquals(0, next.replayJournal());
    }

    @Test
    void aClaimFinishingAfterDisableStaysInTheJournal() throws IOException {
        File file = dir.resolve("disable-journal.json").toFile();
        DeliveryJournal journal = new DeliveryJournal(file);
        journal.load();
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(shop, host, journal, true);
        engine.poll();
        host.runMain();
        host.enabled = false;
        host.runAsync();
        assertEquals(Collections.emptyList(), host.dispatched);
        DeliveryJournal reopened = new DeliveryJournal(file);
        reopened.load();
        assertEquals(Collections.singletonList("give Steve diamond"), reopened.snapshot().get("order_1"));
    }

    @Test
    void aDeliveredOrderLeavesTheJournal() throws IOException {
        DeliveryJournal journal = journal();
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        FakeHost host = new FakeHost();
        engine(shop, host, journal, true).poll();
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(0, journal.size());
    }

    @Test
    void heldOrdersForOfflineBuyersDoNotStarveANewerOrderBehindThem() throws IOException {
        FakeShop shop = new FakeShop();
        for (int i = 0; i < 60; i++) shop.add(FakeShop.order(String.format("order_held%02d", i), "NeverJoins" + i, "give {player} diamond"));
        shop.add(FakeShop.order("order_victim", "VictimPlayer", "lp user {player} parent add vip"));
        FakeHost host = new FakeHost();
        host.online.add("VictimPlayer");
        DeliveryEngine engine = engine(shop, host, journal(), false);
        engine.poll();
        host.drain();
        assertEquals(2, shop.fetches.get());
        assertEquals(Collections.singletonList("order_victim"), shop.claimed);
        assertEquals(Collections.singletonList("lp user VictimPlayer parent add vip"), host.dispatched);

        host.online.add("NeverJoins59");
        engine.poll();
        host.drain();
        assertEquals(Arrays.asList("order_victim", "order_held59"), shop.claimed);
    }

    @Test
    void anOrderRoutedToAnotherBackendIsSkipped() throws IOException {
        JsonObject other = FakeShop.order("order_lobby", "Steve", "give {player} diamond");
        other.addProperty("server", "10.0.0.6:25565");
        JsonObject mine = FakeShop.order("order_survival", "Steve", "say {player}");
        mine.addProperty("server", "10.0.0.5:25565");
        FakeShop shop = new FakeShop().add(other).add(mine).add(FakeShop.order("order_any", "Steve", "eco give {player} 1"));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = new DeliveryEngine(shop, host, journal(), new DeliveryEngine.Settings("10.0.0.5:25565", true, true));
        engine.poll();
        host.drain();
        assertEquals(Arrays.asList("order_survival", "order_any"), shop.claimed);
        assertEquals(Arrays.asList("say Steve", "eco give Steve 1"), host.dispatched);
    }

    @Test
    void aStoppedEngineNeitherPollsNorClaims() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(shop, host);
        engine.poll();
        host.runMain();
        engine.stop();
        host.drain();
        assertFalse(engine.poll());
        assertEquals(0, shop.claims.get());
        assertEquals(Collections.emptyList(), host.dispatched);
    }

    @Test
    void aFailedCommandIsReportedOnceAsyncWithTheIdUsedForTheClaim() throws IOException {
        FakeShop shop = new FakeShop()
                .add(FakeShop.order("order_1~2", "Steve", "give {player} diamond", "broken {player}", "explode {player}"))
                .add(FakeShop.order("order_2", "Alex", "say {player}"));
        FakeHost host = new FakeHost();
        host.failing.add("broken Steve");
        host.throwing.add("explode Steve");
        DeliveryEngine engine = engine(shop, host);
        engine.poll();
        host.runAsync();
        host.runMain();
        assertTrue(shop.failures.isEmpty(), "the report waits for the async thread");
        host.drain();
        assertEquals(Collections.singletonList("order_1~2|Command 2/3 failed or is unknown: broken Steve"), shop.failures);
        assertEquals(Arrays.asList("order_1~2", "order_2"), shop.claimed);
        assertEquals(Collections.singletonList(shop.tokens.get("order_1~2")), shop.failureTokens, "the report carries the claim token of the part");
        assertEquals(Collections.singletonList("Alex:Rank"), host.announced, "an order with a failed command is not announced");
    }

    @Test
    void aFailureReadFromTheFeedbackIsReportedWithTheClaimTokenAndNotAnnounced() throws IOException {
        FakeShop shop = new FakeShop()
                .add(FakeShop.order("order_1", "Steve", "give {player} diamond 2.00", "say {player}"))
                .add(FakeShop.order("order_2", "Alex", "give {player} diamond 2"));
        FakeHost host = new FakeHost();
        host.feedbackFailures.put("give Steve diamond 2.00", "failed with \"Invalid integer '2.00'\"");
        engine(shop, host).poll();
        host.drain();
        assertEquals(Arrays.asList("give Steve diamond 2.00", "say Steve", "give Alex diamond 2"), host.dispatched, "the other commands still run");
        assertEquals(Collections.singletonList("order_1|Command 1/2 failed with \"Invalid integer '2.00'\": give Steve diamond 2.00"), shop.failures);
        assertNotNull(shop.tokens.get("order_1"));
        assertEquals(Collections.singletonList(shop.tokens.get("order_1")), shop.failureTokens);
        assertEquals(Collections.singletonList("Alex:Rank"), host.announced);
        assertTrue(host.warnings.stream().anyMatch(line -> line.contains("order_1 finished with a failed command")));
    }

    @Test
    void aThrownCommandIsReportedWithItsException() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "explode {player}"));
        FakeHost host = new FakeHost();
        host.throwing.add("explode Steve");
        engine(shop, host).poll();
        host.drain();
        assertEquals(Collections.singletonList("order_1|Command 1/1 threw java.lang.IllegalStateException: boom: explode Steve"), shop.failures);
    }

    @Test
    void aFailedReportNeverBreaksDeliveryAndIsNotRetried() throws IOException {
        FakeShop shop = new FakeShop()
                .add(FakeShop.order("order_1", "Steve", "broken {player}"))
                .add(FakeShop.order("order_2", "Alex", "broken {player}"));
        shop.failThrows = true;
        FakeHost host = new FakeHost();
        host.failing.add("broken Steve");
        host.failing.add("broken Alex");
        DeliveryEngine engine = engine(shop, host);
        engine.poll();
        host.drain();
        assertEquals(2, shop.failures.size());
        assertEquals(Collections.emptyList(), host.announced);
        assertEquals(2, count(host, "failed or is unknown: broken"));
        assertEquals(2, count(host, "finished with a failed command"));
        assertEquals(4, host.warnings.size());
        assertEquals(2, host.debugs.stream().filter(d -> d.contains("Could not report the failed command")).count());
        engine.poll();
        host.drain();
        assertEquals(2, shop.failures.size());
    }

    @Test
    void anOlderQuickshopWithoutFailureReportsIsLoggedOnceAtDebug() throws IOException {
        FakeShop shop = new FakeShop()
                .add(FakeShop.order("order_1", "Steve", "broken {player}"))
                .add(FakeShop.order("order_2", "Alex", "broken {player}"));
        shop.failStatus = 404;
        FakeHost host = new FakeHost();
        host.failing.add("broken Steve");
        host.failing.add("broken Alex");
        engine(shop, host).poll();
        host.drain();
        assertEquals(2, shop.failures.size());
        assertEquals(1, host.debugs.stream().filter(d -> d.contains("404")).count());
        assertEquals(0, host.warnings.stream().filter(w -> w.contains("404")).count());
    }

    @Test
    void anOrderTheSellerRetriesRunsAgainWithoutARestart() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        FakeHost host = new FakeHost();
        host.failing.add("give Steve diamond");
        DeliveryEngine engine = engine(shop, host);
        engine.poll();
        host.drain();
        String firstToken = shop.tokens.get("order_1");
        assertEquals(1, shop.failures.size());
        assertEquals(Collections.emptyList(), host.announced);

        host.failing.clear();
        shop.retry("order_1");
        engine.poll();
        host.drain();
        assertEquals(Arrays.asList("give Steve diamond", "give Steve diamond"), host.dispatched);
        assertEquals(Collections.singletonList("Steve:Rank"), host.announced);
        assertNotEquals(firstToken, shop.tokens.get("order_1"), "a retried order is claimed with a new token");

        engine.poll();
        host.drain();
        assertEquals(2, host.dispatched.size(), "a delivered order is not run again");
        assertEquals(2, shop.claims.get());
    }

    @Test
    void aSecondFailureOfARetriedOrderIsReportedToo() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "broken {player}"));
        FakeHost host = new FakeHost();
        host.failing.add("broken Steve");
        DeliveryEngine engine = engine(shop, host);
        engine.poll();
        host.drain();
        shop.retry("order_1");
        engine.poll();
        host.drain();
        assertEquals(2, shop.failures.size());
        assertNotEquals(shop.failureTokens.get(0), shop.failureTokens.get(1));
    }

    @Test
    void anOrderAnotherServerFailedIsPickedUpAfterARetry() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        FakeHost first = new FakeHost();
        first.failing.add("give Steve diamond");
        FakeHost second = new FakeHost();
        DeliveryEngine a = engine(shop, first);
        DeliveryEngine b = engine(shop, second);
        a.poll();
        b.poll();
        first.drain();
        second.drain();
        assertEquals(Collections.emptyList(), second.dispatched);

        shop.retry("order_1");
        b.poll();
        second.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), second.dispatched);
    }

    @Test
    void aListReadBeforeTheDeliveryFinishedNeverRunsTheOrderAgain() throws IOException {
        JsonObject order = FakeShop.order("order_1", "Steve", "give {player} diamond");
        FakeShop shop = new FakeShop().add(order);
        FakeHost host = new FakeHost();
        AtomicInteger claims = new AtomicInteger();
        AtomicInteger fetches = new AtomicInteger();
        DeliveryEngine.Api api = new DeliveryEngine.Api() {
            @Override
            public OrderPage fetch(String cursor) {
                // The second list is read while the order still runs, and it finishes before the list is applied.
                if (fetches.incrementAndGet() == 2) host.drain();
                return new OrderPage(Collections.singletonList(order.deepCopy()), null);
            }

            @Override
            public ClaimResult claim(String orderId) {
                claims.incrementAndGet();
                return shop.claim(orderId);
            }
        };
        DeliveryEngine engine = engine(api, host);
        engine.poll();
        host.runMain();
        engine.poll();
        host.drain();
        assertEquals(1, claims.get());
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
    }
}

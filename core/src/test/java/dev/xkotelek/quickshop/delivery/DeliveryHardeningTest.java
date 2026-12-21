package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeliveryHardeningTest {
    @TempDir
    Path dir;

    private File file(String name) {
        return dir.resolve(name).toFile();
    }

    private static DeliveryJournal open(File file) throws IOException {
        DeliveryJournal journal = new DeliveryJournal(file);
        journal.load();
        return journal;
    }

    private static DeliveryEngine engine(DeliveryEngine.Api api, FakeHost host, DeliveryJournal journal, boolean deliverToOffline) {
        return new DeliveryEngine(api, host, journal, new DeliveryEngine.Settings("", deliverToOffline, true));
    }

    private static long count(List<String> messages, String needle) {
        synchronized (messages) {
            return messages.stream().filter(m -> m.contains(needle)).count();
        }
    }

    private static String[] commands(String prefix, int n) {
        String[] out = new String[n];
        for (int i = 0; i < n; i++) out[i] = prefix + " " + (i + 1);
        return out;
    }

    private abstract static class Wrapped implements DeliveryEngine.Api {
        final FakeShop shop;

        Wrapped(FakeShop shop) {
            this.shop = shop;
        }

        @Override
        public OrderPage fetch(String cursor) throws Exception {
            return fetch(cursor, 50);
        }

        @Override
        public OrderPage fetch(String cursor, int limit) throws Exception {
            return shop.fetch(cursor, limit);
        }

        @Override
        public ClaimResult claim(String orderId) throws Exception {
            return claim(orderId, null);
        }

        @Override
        public ClaimResult claim(String orderId, String claimToken) throws Exception {
            return shop.claim(orderId, claimToken);
        }
    }

    private static DeliveryEngine.Api losingFirstResponse(FakeShop shop, boolean asGatewayPage) {
        AtomicBoolean lost = new AtomicBoolean(false);
        return new Wrapped(shop) {
            @Override
            public ClaimResult claim(String orderId, String claimToken) throws Exception {
                ClaimResult result = shop.claim(orderId, claimToken);
                if (lost.compareAndSet(false, true)) {
                    if (asGatewayPage) return ClaimResult.parse(504, "<html><body>504 Gateway Timeout</body></html>");
                    throw new java.net.SocketTimeoutException("Read timed out");
                }
                return result;
            }
        };
    }

    @Test
    void theClaimTokenIsJournaledBeforeTheClaimIsSent() throws IOException {
        File file = file("token.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        AtomicReference<String> onDisk = new AtomicReference<>();
        DeliveryEngine.Api api = new Wrapped(shop) {
            @Override
            public ClaimResult claim(String orderId, String claimToken) throws Exception {
                onDisk.set(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) + "|" + claimToken);
                return shop.claim(orderId, claimToken);
            }
        };
        FakeHost host = new FakeHost();
        engine(api, host, open(file), true).poll();
        host.drain();
        String[] seen = onDisk.get().split("\\|");
        assertTrue(seen[0].contains("\"state\":\"pending\""));
        assertTrue(seen[0].contains("\"token\":\"" + seen[1] + "\""));
        assertEquals(seen[1], shop.tokens.get("order_1"));
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
    }

    @Test
    void aClaimResponseLostAfterTheServerCommitIsRetriedWithTheSameTokenAndRunsOnce() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "lp user {player} parent add vip"));
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file("lost.json"));
        DeliveryEngine engine = engine(losingFirstResponse(shop, false), host, journal, true);
        engine.poll();
        host.drain();
        assertTrue(shop.delivered.get("order_1"));
        assertEquals(Collections.emptyList(), host.dispatched);
        DeliveryJournal.Entry pending = journal.get("order_1");
        assertNotNull(pending);
        assertEquals(DeliveryJournal.State.PENDING, pending.state);
        assertEquals(shop.tokens.get("order_1"), pending.token);
        assertEquals(1, count(host.warnings, "unconfirmed"));

        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("lp user Steve parent add vip"), host.dispatched);
        assertEquals(0, journal.size());
        assertEquals(2, shop.claims.get());
    }

    @Test
    void aGatewayErrorPageAfterTheCommitIsRetriedAfterARestartAndRunsOnce() throws IOException {
        File file = file("gateway.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond", "say {player}"));
        FakeHost host = new FakeHost();
        DeliveryEngine.Api api = losingFirstResponse(shop, true);
        engine(api, host, open(file), true).poll();
        host.drain();
        assertEquals(Collections.emptyList(), host.dispatched);
        assertTrue(shop.delivered.get("order_1"));

        DeliveryJournal reopened = open(file);
        assertEquals(DeliveryJournal.State.PENDING, reopened.get("order_1").state);
        FakeHost restarted = new FakeHost();
        DeliveryEngine next = engine(api, restarted, reopened, true);
        assertEquals(0, next.replayJournal());
        restarted.drain();
        assertEquals(Arrays.asList("give Steve diamond", "say Steve"), restarted.dispatched);
        assertEquals(0, open(file).size());
        next.poll();
        restarted.drain();
        assertEquals(2, restarted.dispatched.size());
    }

    @Test
    void aDefiniteRefusalDropsThePendingEntryAndAnotherBackendsTokenIsAlreadyDelivered() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        DeliveryEngine.Api refunded = new Wrapped(shop) {
            @Override
            public ClaimResult claim(String orderId, String claimToken) {
                return ClaimResult.parse(409, "{\"error\":true,\"message\":\"Order was refunded\"}");
            }
        };
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file("refused.json"));
        engine(refunded, host, journal, true).poll();
        host.drain();
        assertEquals(0, journal.size());
        assertEquals(1, count(host.warnings, "was not claimed: Order was refunded"));

        shop.claim("order_1", "a-token-of-another-backend");
        FakeHost other = new FakeHost();
        DeliveryJournal second = open(file("other.json"));
        DeliveryEngine.Api stale = new Wrapped(shop) {
            @Override
            public OrderPage fetch(String cursor, int limit) {
                return new OrderPage(Collections.singletonList(FakeShop.order("order_1", "Steve", "give {player} diamond")), null);
            }
        };
        engine(stale, other, second, true).poll();
        other.drain();
        assertEquals(Collections.emptyList(), other.dispatched);
        assertEquals(0, second.size());
    }

    @Test
    void twoJournalsOnOneFileNeverResurrectNorDropEachOthersEntries() throws IOException {
        File file = file("shared.json");
        DeliveryJournal first = open(file);
        first.add("order_a", Collections.singletonList("say a"));
        DeliveryJournal second = open(file);
        first.add("order_b", Collections.singletonList("say b"));
        second.remove("order_a");
        first.add("order_c", Collections.singletonList("say c"));
        assertEquals(new HashSet<>(Arrays.asList("order_b", "order_c")), open(file).snapshot().keySet());
        second.add("order_d", Collections.singletonList("say d"));
        first.remove("order_b");
        assertEquals(new HashSet<>(Arrays.asList("order_c", "order_d")), open(file).snapshot().keySet());
    }

    @Test
    void aStaleEngineAfterAReloadNeitherRunsTheOrderTwiceNorLosesIt() throws Exception {
        File file = file("reload.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "lp user {player} parent add vip"));
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean block = new AtomicBoolean(true);
        DeliveryEngine.Api api = new Wrapped(shop) {
            @Override
            public ClaimResult claim(String orderId, String claimToken) throws Exception {
                ClaimResult result = shop.claim(orderId, claimToken);
                if (block.compareAndSet(true, false)) {
                    committed.countDown();
                    assertTrue(release.await(10, TimeUnit.SECONDS));
                }
                return result;
            }
        };
        FakeHost old = new FakeHost();
        DeliveryEngine stale = engine(api, old, open(file), true);
        stale.poll();
        old.runMain();
        Thread claim = new Thread(old.next(old.async));
        claim.start();
        assertTrue(committed.await(10, TimeUnit.SECONDS));
        stale.stop(100);
        assertEquals(1, stale.claimsInFlight());

        DeliveryJournal reopened = open(file);
        assertEquals(DeliveryJournal.State.PENDING, reopened.get("order_1").state);
        FakeHost fresh = new FakeHost();
        DeliveryEngine successor = engine(api, fresh, reopened, true);
        successor.replayJournal();
        fresh.drain();
        assertEquals(Collections.singletonList("lp user Steve parent add vip"), fresh.dispatched);

        release.countDown();
        claim.join(10000);
        old.drain();
        assertEquals(Collections.emptyList(), old.dispatched);
        assertEquals(1, count(old.warnings, "could not record it"));
        assertEquals(0, open(file).size());
        successor.poll();
        fresh.drain();
        assertEquals(1, fresh.dispatched.size());
    }

    @Test
    void stopWaitsForAnInFlightClaimSoItsResultReachesTheJournal() throws Exception {
        File file = file("wait.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        CountDownLatch entered = new CountDownLatch(1);
        DeliveryEngine.Api api = new Wrapped(shop) {
            @Override
            public ClaimResult claim(String orderId, String claimToken) throws Exception {
                entered.countDown();
                Thread.sleep(300);
                return shop.claim(orderId, claimToken);
            }
        };
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(api, host, open(file), true);
        engine.poll();
        host.runMain();
        Thread claim = new Thread(host.next(host.async));
        claim.start();
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        long start = System.nanoTime();
        host.enabled = false;
        engine.stop(10000);
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        claim.join(10000);
        assertTrue(waited < 10000, "waited " + waited);
        assertEquals(0, engine.claimsInFlight());
        assertEquals(DeliveryJournal.State.READY, open(file).get("order_1").state);

        FakeHost restarted = new FakeHost();
        DeliveryEngine next = engine(shop, restarted, open(file), true);
        assertEquals(0, next.replayJournal());
        restarted.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), restarted.dispatched);
    }

    @Test
    void aBacklogLargerThanTheJournalNeverClaimsMoreThanARestartCanReplay() throws IOException {
        File file = file("backlog.json");
        FakeShop shop = new FakeShop();
        for (int i = 0; i < 300; i++) shop.add(FakeShop.order(String.format("order_%03d", i), "Steve", "give {player} diamond " + i));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(shop, host, open(file), true);
        engine.poll();
        host.runMain();
        assertEquals(DeliveryJournal.MAX_ENTRIES, host.async.size());
        host.runAsync();
        host.main.clear();
        assertEquals(DeliveryJournal.MAX_ENTRIES, shop.claimed.size());
        assertEquals(1, count(host.warnings, "The delivery journal is full"));

        DeliveryJournal reopened = open(file);
        assertEquals(DeliveryJournal.MAX_ENTRIES, reopened.size());
        FakeHost restarted = new FakeHost();
        DeliveryEngine next = engine(shop, restarted, reopened, true);
        assertEquals(0, next.replayJournal());
        restarted.drain();
        Set<String> expected = new HashSet<>();
        for (String id : shop.claimed) expected.add("give Steve diamond " + Integer.parseInt(id.substring(6)));
        assertEquals(expected, new HashSet<>(restarted.dispatched));
        assertEquals(DeliveryJournal.MAX_ENTRIES, restarted.dispatched.size());
        assertEquals(0, open(file).size());

        next.poll();
        restarted.drain();
        assertEquals(300, restarted.dispatched.size());
        assertTrue(shop.delivered.values().stream().allMatch(Boolean::booleanValue));
    }

    @Test
    void aJournalWithMoreEntriesThanItsCapFailsLoudlyAndIsKept() throws IOException {
        JsonArray list = new JsonArray();
        for (int i = 0; i <= DeliveryJournal.MAX_ENTRIES; i++) {
            JsonObject item = new JsonObject();
            item.addProperty("id", "order_" + i);
            JsonArray commands = new JsonArray();
            commands.add("say " + i);
            item.add("commands", commands);
            list.add(item);
        }
        JsonObject root = new JsonObject();
        root.add("orders", list);
        File file = file("over.json");
        byte[] bytes = Json.toJson(root).getBytes(StandardCharsets.UTF_8);
        Files.write(file.toPath(), bytes);
        IOException e = assertThrows(IOException.class, new DeliveryJournal(file)::load);
        assertTrue(e.getMessage().contains("more than " + DeliveryJournal.MAX_ENTRIES));
        assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
    }

    @Test
    void writesPastTheEntryOrByteCapAreRefusedAndLeaveTheFileReadable() throws IOException {
        File file = file("caps.json");
        DeliveryJournal journal = open(file);
        for (int i = 0; i < DeliveryJournal.MAX_ENTRIES; i++) journal.add("order_" + i, Collections.singletonList("say " + i));
        assertThrows(DeliveryJournal.FullException.class, () -> journal.add("order_extra", Collections.singletonList("say extra")));
        assertEquals(DeliveryJournal.MAX_ENTRIES, open(file).size());

        File big = file("bytes.json");
        DeliveryJournal small = open(big);
        small.add("order_small", Collections.singletonList("say small"));
        List<String> huge = new ArrayList<>();
        char[] filler = new char[64 * 1024];
        Arrays.fill(filler, 'x');
        for (int i = 0; i < 70; i++) huge.add("say " + new String(filler));
        assertThrows(DeliveryJournal.FullException.class, () -> small.add("order_huge", huge));
        assertEquals(Collections.singleton("order_small"), open(big).snapshot().keySet());
    }

    @Test
    void anOldJournalWithoutStateOrNicknameStillReplays() throws IOException {
        File file = file("old.json");
        Files.write(file.toPath(), "{\"orders\":[{\"id\":\"order_old\",\"commands\":[\"say old\"]}]}".getBytes(StandardCharsets.UTF_8));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(new FakeShop(), host, open(file), false);
        assertEquals(1, engine.replayJournal());
        assertEquals(Collections.singletonList("say old"), host.dispatched);
        assertEquals(1, count(host.warnings, "has no nickname"));
    }

    private FakeShop crashAfterClaim(File file, boolean deliverToOffline, String... commandList) throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", commandList));
        FakeHost host = new FakeHost();
        host.online.add("Steve");
        engine(shop, host, open(file), deliverToOffline).poll();
        host.runMain();
        host.runAsync();
        host.main.clear();
        assertEquals(DeliveryJournal.State.READY, open(file).get("order_1").state);
        return shop;
    }

    @Test
    void aJournaledOrderHeldForAnOfflineBuyerWaitsAndRunsOnceTheyJoin() throws IOException {
        File file = file("hold.json");
        FakeShop shop = crashAfterClaim(file, false, "give {player} diamond");
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(shop, host, journal, false);
        assertEquals(0, engine.replayJournal());
        host.drain();
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.emptyList(), host.dispatched);
        assertEquals(1, journal.size());
        assertEquals(1, count(host.infos, "waits until Steve is online"));

        host.online.add("Steve");
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(0, open(file).size());
        assertEquals(Collections.singletonList("Steve:Rank"), host.announced);
    }

    @Test
    void outsideHoldModeAJournaledOrderReplaysAtStartup() throws IOException {
        File file = file("nohold.json");
        FakeShop shop = crashAfterClaim(file, true, "give {player} diamond");
        FakeHost host = new FakeHost();
        assertEquals(0, engine(shop, host, open(file), true).replayJournal());
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
    }

    @Test
    void aJournalRetryNeverDispatchesAnOrderWhoseDeliveryIsAlreadyQueued() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(shop, host, open(file("queued.json")), true);
        engine.poll();
        host.runMain();
        host.runAsync();
        assertEquals(1, host.main.size());
        engine.poll();
        assertEquals(0, host.async.size());
        assertEquals(1, host.main.size());
        assertEquals(0, engine.replayJournal());
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
    }

    private int pollsUntilDelivered(int held) throws IOException {
        FakeShop shop = new FakeShop();
        for (int i = 0; i < held; i++) shop.add(FakeShop.order(String.format("order_held%05d", i), "Ghost" + i, "give {player} bread"));
        shop.add(FakeShop.order("order_victim", "Steve", "lp user {player} parent add vip"));
        FakeHost host = new FakeHost();
        host.online.add("Steve");
        File file = file("held-" + held + ".json");
        DeliveryEngine engine = engine(shop, host, open(file), false);
        for (int poll = 1; poll <= 20; poll++) {
            engine.poll();
            host.drain();
            if (host.dispatched.contains("lp user Steve parent add vip")) {
                assertEquals(Collections.singletonList("order_victim"), shop.claimed);
                return poll;
            }
        }
        return -1;
    }

    @Test
    void moreThanFiveHundredHeldOrdersNeverStarveAnOrderBehindThem() throws IOException {
        assertEquals(1, pollsUntilDelivered(499));
        assertEquals(2, pollsUntilDelivered(500));
        assertEquals(2, pollsUntilDelivered(501));
        assertEquals(5, pollsUntilDelivered(2000));
    }

    @Test
    void theHeadOfTheQueueIsVisitedAgainAfterTheEnd() throws IOException {
        FakeShop shop = new FakeShop();
        for (int i = 0; i < 600; i++) shop.add(FakeShop.order(String.format("order_held%05d", i), "Ghost" + i, "give {player} bread"));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(shop, host, open(file("wrap.json")), false);
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        host.online.add("Ghost3");
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("order_held00003"), shop.claimed);
    }

    @Test
    void anOversizedPageFallsBackToSmallerPagesAndWarnsOncePerCursor() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        DeliveryEngine.Api api = new Wrapped(shop) {
            @Override
            public OrderPage fetch(String cursor, int limit) throws Exception {
                if (limit > 1) {
                    shop.fetches.incrementAndGet();
                    shop.limits.add(limit);
                    throw new Http.TooLargeException(Http.MAX_BODY_BYTES);
                }
                return shop.fetch(cursor, limit);
            }
        };
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(api, host, open(file("oversized.json")), true);
        for (int i = 0; i < 3; i++) {
            engine.poll();
            host.drain();
        }
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(Arrays.asList(50, 10, 1), shop.limits.subList(0, 3));
        assertEquals(1, count(host.warnings, "Could not read the order page at the start of the queue"));
    }

    @Test
    void aPageThatCannotBeReadAtAnySizeKeepsTheOrdersBeforeItAndWarnsOnce() throws IOException {
        FakeShop shop = new FakeShop();
        for (int i = 0; i < 60; i++) shop.add(FakeShop.order(String.format("order_%03d", i), "Steve", "say " + i));
        AtomicInteger headFetches = new AtomicInteger();
        DeliveryEngine.Api api = new Wrapped(shop) {
            @Override
            public OrderPage fetch(String cursor, int limit) throws Exception {
                if (cursor == null) {
                    headFetches.incrementAndGet();
                    return shop.fetch(null, limit);
                }
                throw new Http.TooLargeException(Http.MAX_BODY_BYTES);
            }
        };
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(api, host, open(file("stuck.json")), true);
        engine.poll();
        host.drain();
        assertEquals(50, host.dispatched.size());
        engine.poll();
        host.drain();
        assertEquals(2, headFetches.get());
        assertEquals(1, count(host.warnings, "The orders after it wait for the next poll"));
    }

    @Test
    void anApiErrorIsNotRetriedWithSmallerPages() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        DeliveryEngine.Api api = new Wrapped(new FakeShop()) {
            @Override
            public OrderPage fetch(String cursor, int limit) throws Exception {
                calls.incrementAndGet();
                return OrderPage.parse(401, "{\"error\":true,\"message\":\"Invalid API key\"}");
            }
        };
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(api, host, open(file("api.json")), true);
        engine.poll();
        engine.poll();
        assertEquals(2, calls.get());
        assertEquals(1, count(host.warnings, "Invalid API key"));
    }

    @Test
    void anOversizedOrderIsSkippedWithOneWarningAndTheNextOrderIsDelivered() throws IOException {
        JsonObject huge = FakeShop.order("order_huge", "Steve");
        huge.addProperty("actions", "");
        huge.addProperty("oversized", true);
        FakeShop shop = new FakeShop().add(huge).add(FakeShop.order("order_next", "Alex", "say {player}"));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(shop, host, open(file("skip.json")), true);
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("order_next"), shop.claimed);
        assertEquals(Collections.singletonList("say Alex"), host.dispatched);
        assertEquals(1, count(host.warnings, "Order order_huge is too large"));
    }

    @Test
    void aLargeOrderRunsAtMostFiftyCommandsPerTickAndCheckpointsEachOne() throws IOException {
        File file = file("ticks.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_big", "Steve", commands("give {player} bread", 120)));
        FakeHost host = new FakeHost();
        engine(shop, host, open(file), true).poll();
        host.runMain();
        host.runAsync();
        host.next(host.main).run();
        assertEquals(DeliveryEngine.COMMANDS_PER_TICK, host.dispatched.size());
        assertEquals(1, host.main.size());
        assertEquals(DeliveryEngine.COMMANDS_PER_TICK, open(file).get("order_big").done);
        host.next(host.main).run();
        assertEquals(100, host.dispatched.size());
        host.next(host.main).run();
        assertEquals(120, host.dispatched.size());
        assertEquals(0, host.main.size());
        assertEquals(0, open(file).size());
        assertEquals(Collections.singletonList("Steve:Rank"), host.announced);
    }

    @Test
    void aCrashMidOrderNeverRunsTheInterruptedCommandAgainAndRunsTheRest() throws IOException {
        File file = file("resume.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "c1 {player}", "c2 {player}", "c3 {player}", "c4 {player}", "c5 {player}"));
        FakeHost host = new FakeHost();
        host.crashing.add("c3 Steve");
        engine(shop, host, open(file), true).poll();
        host.runMain();
        host.runAsync();
        assertThrows(FakeHost.Crash.class, () -> host.next(host.main).run());
        assertEquals(Arrays.asList("c1 Steve", "c2 Steve"), host.dispatched);

        DeliveryJournal reopened = open(file);
        assertEquals(2, reopened.get("order_1").done);
        assertEquals(3, reopened.get("order_1").started);
        FakeHost restarted = new FakeHost();
        assertEquals(1, engine(new FakeShop(), restarted, reopened, true).replayJournal());
        // c3 was being dispatched when the server died: it may have taken effect, so it is reported, never rerun.
        assertEquals(Arrays.asList("c4 Steve", "c5 Steve"), restarted.dispatched);
        assertEquals(1, count(restarted.infos, "2 already ran, 1 interrupted"));
        assertEquals(1, count(restarted.warnings, "Command 3/5 of order order_1 was running when the server stopped"));
        assertEquals(1, count(restarted.warnings, ": c3 Steve"));
        assertEquals(0, open(file).size());
    }

    @Test
    void aCommandThatTookEffectRightBeforeACrashIsNotDeliveredAgainWhenADisputeOpensBeforeTheRestart() throws IOException {
        File file = file("crash-dispute.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond 64", "lp user {player} parent add vip"));
        DisputingQuickshop api = new DisputingQuickshop(shop);
        FakeHost host = new FakeHost();
        host.online.add("Steve");
        host.crashingAfter.add("give Steve diamond 64");
        DeliveryEngine engine = engine(api, host, open(file), true);
        engine.poll();
        host.runMain();
        host.runAsync();
        // The diamonds are handed out, then the server dies before the journal records it.
        assertThrows(FakeHost.Crash.class, () -> host.next(host.main).run());
        assertEquals(Collections.singletonList("give Steve diamond 64"), host.dispatched);
        String token = shop.tokens.get("order_1");
        assertTrue(shop.delivered.get("order_1"));

        // The buyer disputes the payment while the server is down.
        api.disputed.add("order_1");
        int claimsBefore = shop.claims.get();
        FakeHost restarted = new FakeHost();
        restarted.online.add("Steve");
        DeliveryEngine next = engine(api, restarted, open(file), true);
        next.replayJournal();
        restarted.drain();
        next.poll();
        restarted.drain();

        // The order is not handed back to quickshop, so winning the dispute cannot list it again.
        assertEquals(claimsBefore, shop.claims.get());
        assertTrue(shop.delivered.get("order_1"));
        assertEquals(token, shop.tokens.get("order_1"));
        api.disputed.remove("order_1");
        for (int i = 0; i < 3; i++) {
            next.poll();
            restarted.drain();
        }
        assertEquals(Collections.singletonList("lp user Steve parent add vip"), restarted.dispatched);
        assertEquals(1, count(restarted.warnings, ": give Steve diamond 64"));
        assertEquals(0, open(file).size());
    }

    @Test
    void aStartupReplaySpreadsALargeEntryOverTicks() throws IOException {
        File file = file("replay-ticks.json");
        DeliveryJournal journal = open(file);
        journal.add("order_big", Arrays.asList(commands("say", 120)));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(new FakeShop(), host, open(file), true);
        assertEquals(1, engine.replayJournal());
        assertEquals(DeliveryEngine.COMMANDS_PER_TICK, host.dispatched.size());
        assertEquals(1, host.main.size());
        host.drain();
        assertEquals(Arrays.asList(commands("say", 120)), host.dispatched);
        assertEquals(0, open(file).size());
    }

    private static String repeat(char c, int n) {
        char[] out = new char[n];
        Arrays.fill(out, c);
        return new String(out);
    }

    @Test
    void theDeployedQuickshopWithoutClaimedStillDeliversALostClaimOnceAfterARetryAndARestart() throws IOException {
        File file = file("legacy.json");
        FakeShop shop = new FakeShop()
                .add(FakeShop.order("order_1", "Steve", "lp user {player} parent add vip"))
                .add(FakeShop.order("order_2", "Alex", "give {player} gold"));
        shop.legacyComplete = true;
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(losingFirstResponse(shop, false), host, journal, true);
        engine.poll();
        host.drain();
        assertTrue(shop.delivered.get("order_1"));
        assertEquals(DeliveryJournal.State.PENDING, journal.get("order_1").state);
        assertEquals(Collections.singletonList("give Alex gold"), host.dispatched);

        engine.stop();
        FakeHost restarted = new FakeHost();
        DeliveryEngine next = engine(shop, restarted, open(file), true);
        next.replayJournal();
        restarted.drain();
        next.poll();
        restarted.drain();
        assertEquals(Collections.singletonList("lp user Steve parent add vip"), restarted.dispatched);
        assertEquals(0, open(file).size());
        assertEquals(0, count(host.warnings, "was not claimed") + count(restarted.warnings, "was not claimed"));
        assertEquals(1, count(restarted.warnings, "runs an older version"));
    }

    @Test
    void authAndConfigErrorsOnARetryKeepThePendingClaimUntilTheKeyIsFixed() throws IOException {
        File file = file("auth.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "lp user {player} parent add vip"));
        AtomicBoolean lost = new AtomicBoolean(false);
        AtomicReference<String[]> answer = new AtomicReference<>();
        DeliveryEngine.Api api = new Wrapped(shop) {
            @Override
            public ClaimResult claim(String orderId, String claimToken) throws Exception {
                String[] fixed = answer.get();
                if (fixed != null) return ClaimResult.parse(Integer.parseInt(fixed[0]), fixed[1]);
                ClaimResult result = shop.claim(orderId, claimToken);
                if (lost.compareAndSet(false, true)) throw new java.net.SocketTimeoutException("Read timed out");
                return result;
            }
        };
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(api, host, journal, true);
        engine.poll();
        host.drain();
        String token = journal.get("order_1").token;
        assertEquals(token, shop.tokens.get("order_1"));
        String[][] errors = {
                {"401", "{\"error\":true,\"message\":\"Invalid API key\"}"},
                {"401", "{\"error\":true,\"message\":\"Missing API key\"}"},
                {"400", "{\"error\":true,\"message\":\"Missing shop_id\"}"},
                {"404", "{\"error\":true,\"message\":\"No shop with that id for this key\"}"},
                {"403", "{\"error\":true,\"message\":\"Forbidden\"}"},
        };
        for (String[] error : errors) {
            answer.set(error);
            engine.poll();
            host.drain();
            DeliveryJournal.Entry entry = open(file).get("order_1");
            assertNotNull(entry, error[0] + " " + error[1]);
            assertEquals(DeliveryJournal.State.PENDING, entry.state);
            assertEquals(token, entry.token);
        }
        assertEquals(Collections.emptyList(), host.dispatched);
        assertEquals(0, count(host.warnings, "was not claimed"));

        answer.set(null);
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("lp user Steve parent add vip"), host.dispatched);
        assertEquals(0, open(file).size());
    }

    @Test
    void anOrderThatNoLongerExistsDropsItsPendingClaim() throws IOException {
        File file = file("gone.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(losingFirstResponse(shop, true), host, journal, true);
        engine.poll();
        host.drain();
        assertEquals(DeliveryJournal.State.PENDING, journal.get("order_1").state);
        shop.delivered.remove("order_1");
        shop.orders.remove("order_1");
        engine.poll();
        host.drain();
        assertEquals(0, open(file).size());
        assertEquals(1, count(host.warnings, "was not claimed: Order not found"));
        assertEquals(Collections.emptyList(), host.dispatched);
    }

    private static void claimThenGoOffline(FakeShop shop, FakeHost host, DeliveryEngine engine, String nickname) {
        host.online.add(nickname);
        engine.poll();
        host.runMain();
        host.runAsync();
        host.online.remove(nickname);
        host.runMain();
    }

    @Test
    void aFullJournalOfOrdersHeldForAnOfflineBuyerNeverStopsAnOrderForAnOnlineBuyer() throws IOException {
        File file = file("held-full.json");
        FakeShop shop = new FakeShop();
        shop.pageSize = 500;
        for (int i = 0; i < DeliveryJournal.MAX_ENTRIES; i++) shop.add(FakeShop.order(String.format("order_ghost%03d", i), "Ghost", "give {player} bread " + i));
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(shop, host, journal, false);
        claimThenGoOffline(shop, host, engine, "Ghost");
        assertEquals(DeliveryJournal.MAX_ENTRIES, shop.claimed.size());
        assertEquals(DeliveryJournal.MAX_ENTRIES, journal.size());
        assertEquals(Collections.emptyList(), host.dispatched);

        shop.add(FakeShop.order("order_alex", "Alex", "give {player} diamond"));
        host.online.add("Alex");
        int polls = 0;
        while (!host.dispatched.contains("give Alex diamond") && polls < 20) {
            engine.poll();
            host.drain();
            polls++;
        }
        assertEquals(2, polls);
        assertEquals(1, count(host.dispatched, "give Ghost bread"));
        assertEquals(1, count(host.warnings, "full of orders held for offline buyers"));
        assertEquals(0, count(host.warnings, "The delivery journal is full, new orders wait"));
        assertEquals(DeliveryJournal.MAX_ENTRIES - 1, open(file).size());

        host.online.add("Ghost");
        engine.poll();
        host.drain();
        Set<String> ghost = new HashSet<>();
        for (String command : host.dispatched) if (command.startsWith("give Ghost bread")) assertTrue(ghost.add(command));
        assertEquals(DeliveryJournal.MAX_ENTRIES, ghost.size());
        assertEquals(0, open(file).size());
    }

    @Test
    void heldOrdersThatFillTheJournalBytesNeverStopAnOrderForAnOnlineBuyer() throws IOException {
        File file = file("held-bytes.json");
        FakeShop shop = new FakeShop();
        for (int i = 0; i < 19; i++) shop.add(FakeShop.order(String.format("order_ghost%02d", i), "Ghost", "say " + i + " " + repeat('x', 200000)));
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(shop, host, journal, false);
        claimThenGoOffline(shop, host, engine, "Ghost");
        assertEquals(19, journal.size());

        shop.add(FakeShop.order("order_alex", "Alex", "say {player} " + repeat('y', 400000)));
        host.online.add("Alex");
        int polls = 0;
        while (count(host.dispatched, "say Alex") == 0 && polls < 20) {
            engine.poll();
            host.drain();
            polls++;
        }
        assertEquals(2, polls);
        assertEquals(2, host.dispatched.size());
        assertEquals(1, count(host.dispatched, "say Alex"));
        assertEquals(1, count(host.warnings, "full of orders held for offline buyers"));
        assertEquals(18, open(file).size());
    }

    @Test
    void ordersWithoutCommandsCountAgainstTheTickBudgetAndEachTickRewritesTheJournalOnce() throws IOException {
        File file = file("empty-orders.json");
        FakeShop shop = new FakeShop();
        shop.pageSize = 500;
        for (int i = 0; i < 200; i++) shop.add(FakeShop.order(String.format("order_%03d", i), "Steve"));
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(shop, host, open(file), true);
        engine.poll();
        host.runMain();
        host.runAsync();
        assertEquals(200, open(file).size());
        List<Integer> onDisk = new ArrayList<>();
        host.onAnnounce = nickname -> {
            try {
                onDisk.add(open(file).size());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        };
        int ticks = 0;
        Runnable tick;
        while ((tick = host.next(host.main)) != null) {
            int before = host.announced.size();
            int size = open(file).size();
            tick.run();
            ticks++;
            assertEquals(Math.min(DeliveryEngine.COMMANDS_PER_TICK, size), host.announced.size() - before);
            assertEquals(size - (host.announced.size() - before), open(file).size());
        }
        assertEquals(4, ticks);
        assertEquals(200, host.announced.size());
        for (int i = 0; i < onDisk.size(); i++) assertEquals(200 - (i / 50) * 50, (int) onDisk.get(i));
        assertEquals(0, open(file).size());
    }

    private static int pollUntil(DeliveryEngine engine, FakeHost host, BooleanSupplier done, int max) {
        int polls = 0;
        while (!done.getAsBoolean() && polls < max) {
            engine.poll();
            host.drain();
            polls++;
        }
        return polls;
    }

    private static DeliveryEngine.Api unconfirmedWhile(FakeShop shop, String prefix, AtomicBoolean down) {
        return new Wrapped(shop) {
            @Override
            public ClaimResult claim(String orderId, String claimToken) throws Exception {
                if (orderId.startsWith(prefix) && down.get()) return ClaimResult.parse(503, "{\"error\":true,\"message\":\"upstream\"}");
                return shop.claim(orderId, claimToken);
            }
        };
    }

    @Test
    void heldOrdersAreNeverReleasedWhileClaimsInProgressFillTheJournalBytes() throws IOException {
        File file = file("held-active-bytes.json");
        FakeShop shop = new FakeShop();
        shop.pageSize = 500;
        shop.add(FakeShop.order("order_ghost", "Ghost", "give {player} diamond 64"));
        AtomicBoolean down = new AtomicBoolean(true);
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(unconfirmedWhile(shop, "order_big", down), host, journal, false);
        claimThenGoOffline(shop, host, engine, "Ghost");
        for (int i = 0; i < 19; i++) shop.add(FakeShop.order(String.format("order_big%02d", i), "Alex", "say " + i + " " + repeat('x', 200000)));
        host.online.add("Alex");
        engine.poll();
        host.drain();
        assertEquals(20, journal.size());

        shop.add(FakeShop.order("order_alex", "Alex", "say {player} " + repeat('y', 400000)));
        for (int i = 0; i < 5; i++) {
            engine.poll();
            host.drain();
        }
        assertEquals(0, count(host.dispatched, "give Ghost"));
        assertEquals(0, count(host.warnings, "full of orders held for offline buyers"));
        assertEquals(1, count(host.warnings, "The delivery journal is full, new orders wait"));
        assertFalse(shop.delivered.get("order_alex"));

        down.set(false);
        pollUntil(engine, host, () -> count(host.dispatched, "say Alex") > 0, 10);
        assertEquals(1, count(host.dispatched, "say Alex"));
        assertEquals(20, host.dispatched.size());
        assertEquals(0, count(host.dispatched, "give Ghost"));
        assertEquals(0, count(host.warnings, "full of orders held for offline buyers"));
        assertEquals(Collections.singletonList("order_ghost"), new ArrayList<>(open(file).snapshot().keySet()));
    }

    @Test
    void anOrderLargerThanTheJournalOnItsOwnNeverReleasesHeldOrders() throws IOException {
        File file = file("held-unfittable.json");
        FakeShop shop = new FakeShop();
        for (int i = 0; i < 5; i++) shop.add(FakeShop.order("order_ghost" + i, "Ghost", "give {player} diamond " + i));
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(shop, host, journal, false);
        claimThenGoOffline(shop, host, engine, "Ghost");
        assertEquals(5, journal.size());

        shop.add(FakeShop.order("order_huge", "Alex", "say " + repeat('<', 720000)));
        host.online.add("Alex");
        for (int i = 0; i < 8; i++) {
            engine.poll();
            host.drain();
        }
        assertEquals(Collections.emptyList(), host.dispatched);
        assertFalse(shop.delivered.get("order_huge"));
        assertEquals(1, count(host.warnings, "Order order_huge is too large for the delivery journal"));
        assertEquals(0, count(host.warnings, "full of orders held for offline buyers"));
        assertEquals(5, open(file).size());
    }

    @Test
    void aJournalFullOfHeldOrdersAndOneClaimInProgressWaitsForThatClaimInsteadOfReleasing() throws IOException {
        File file = file("held-active-count.json");
        FakeShop shop = new FakeShop();
        shop.pageSize = 500;
        for (int i = 0; i < DeliveryJournal.MAX_ENTRIES - 1; i++) shop.add(FakeShop.order(String.format("order_ghost%03d", i), "Ghost", "give {player} bread " + i));
        AtomicBoolean down = new AtomicBoolean(true);
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(unconfirmedWhile(shop, "order_bob", down), host, journal, false);
        claimThenGoOffline(shop, host, engine, "Ghost");
        assertEquals(DeliveryJournal.MAX_ENTRIES - 1, journal.size());

        shop.add(FakeShop.order("order_bob", "Bob", "give {player} apple"));
        host.online.add("Bob");
        engine.poll();
        host.drain();
        assertEquals(DeliveryJournal.MAX_ENTRIES, journal.size());

        shop.add(FakeShop.order("order_alex", "Alex", "give {player} diamond"));
        host.online.add("Alex");
        for (int i = 0; i < 3; i++) {
            engine.poll();
            host.drain();
        }
        assertEquals(Collections.emptyList(), host.dispatched);
        assertFalse(shop.delivered.get("order_alex"));
        assertEquals(0, count(host.warnings, "full of orders held for offline buyers"));

        down.set(false);
        pollUntil(engine, host, () -> host.dispatched.contains("give Alex diamond"), 10);
        assertEquals(Arrays.asList("give Bob apple", "give Alex diamond"), host.dispatched);
        assertEquals(0, count(host.warnings, "full of orders held for offline buyers"));
        assertEquals(DeliveryJournal.MAX_ENTRIES - 1, open(file).size());
    }

    private static final class DeployedQuickshop implements DeliveryEngine.Api {
        final Map<String, JsonObject> orders = new LinkedHashMap<>();
        final Set<String> delivered = new HashSet<>();
        final List<String> claims = new ArrayList<>();
        int headBytes;

        DeployedQuickshop add(JsonObject order) {
            orders.put(order.get("id").getAsString(), order);
            return this;
        }

        synchronized String body() {
            JsonArray list = new JsonArray();
            for (Map.Entry<String, JsonObject> entry : orders.entrySet()) {
                if (delivered.contains(entry.getKey())) continue;
                if (list.size() == 50) break;
                list.add(entry.getValue().deepCopy());
            }
            JsonObject root = new JsonObject();
            root.addProperty("error", false);
            root.add("orders", list);
            return Json.toJson(root);
        }

        @Override
        public OrderPage fetch(String cursor) throws Exception {
            return fetch(cursor, 50);
        }

        @Override
        public synchronized OrderPage fetch(String cursor, int limit) throws Exception {
            byte[] bytes = body().getBytes(StandardCharsets.UTF_8);
            headBytes = bytes.length;
            if (bytes.length <= Http.MAX_BODY_BYTES) return OrderPage.parse(200, new String(bytes, StandardCharsets.UTF_8));
            return OrderPage.parseTruncated(200, new String(bytes, 0, Http.MAX_BODY_BYTES, StandardCharsets.UTF_8));
        }

        @Override
        public ClaimResult claim(String orderId) {
            return claim(orderId, null);
        }

        @Override
        public synchronized ClaimResult claim(String orderId, String claimToken) {
            if (!orders.containsKey(orderId)) return ClaimResult.parse(404, "{\"error\":true,\"message\":\"Order not found\"}");
            claims.add(orderId);
            delivered.add(orderId);
            return ClaimResult.parse(200, "{\"error\":false,\"message\":\"order completed\"}");
        }
    }

    @Test
    void theDeployedQuickshopListWithFiftyOrdersThePluginCannotDeliverIsReportedLoudlyNotSilently() throws IOException {
        DeployedQuickshop api = new DeployedQuickshop();
        for (int i = 0; i < 50; i++) api.add(FakeShop.order("order_bad" + i, i % 2 == 0 ? ".BedrockGuy" : "Two Words", "give {player} dirt"));
        api.add(FakeShop.order("order_alex", "Alex", "give {player} diamond"));
        FakeHost host = new FakeHost();
        host.online.add("Alex");
        DeliveryEngine engine = engine(api, host, open(file("legacy-blocked.json")), true);
        for (int i = 0; i < 4; i++) {
            engine.poll();
            host.drain();
        }
        assertEquals(Collections.emptyList(), api.claims);
        assertEquals(1, count(host.warnings, "sent the order list without a cursor"));
        assertEquals(1, count(host.warnings, "none of the 50 it sent can be delivered now"));
        assertEquals(50, count(host.warnings, "has an invalid or missing nickname"));

        for (int i = 0; i < 50; i++) api.delivered.add("order_bad" + i);
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("order_alex"), api.claims);
        assertEquals(Collections.singletonList("give Alex diamond"), host.dispatched);
    }

    @Test
    void aDeployedQuickshopListLargerThanTheBodyCapDeliversTheOrdersThatFitInsteadOfFailingEveryPoll() throws IOException {
        DeployedQuickshop api = new DeployedQuickshop();
        for (int i = 0; i < 5; i++) api.add(FakeShop.order("order_" + i, "Alex", "say " + i + " " + repeat('x', 300000)));
        FakeHost host = new FakeHost();
        host.online.add("Alex");
        DeliveryJournal journal = open(file("legacy-truncated.json"));
        DeliveryEngine engine = engine(api, host, journal, true);
        engine.poll();
        host.drain();
        assertEquals(Arrays.asList("order_0", "order_1", "order_2"), api.claims);
        assertEquals(1, count(host.warnings, "Only the first 3 orders were read"));
        engine.poll();
        host.drain();
        assertEquals(Arrays.asList("order_0", "order_1", "order_2", "order_3", "order_4"), api.claims);
        assertEquals(5, host.dispatched.size());
        assertEquals(0, journal.size());
        assertEquals(1, count(host.warnings, "Only the first 3 orders were read"));
    }

    @Test
    void aDeployedQuickshopOrderLargerThanTheBodyCapOnItsOwnIsReportedOnce() throws IOException {
        DeployedQuickshop api = new DeployedQuickshop();
        api.add(FakeShop.order("order_huge", "Alex", "say " + repeat('x', Http.MAX_BODY_BYTES)));
        FakeHost host = new FakeHost();
        host.online.add("Alex");
        DeliveryEngine engine = engine(api, host, open(file("legacy-huge.json")), true);
        for (int i = 0; i < 3; i++) {
            engine.poll();
            host.drain();
        }
        assertTrue(api.headBytes > Http.MAX_BODY_BYTES);
        assertEquals(Collections.emptyList(), api.claims);
        assertEquals(1, count(host.warnings, "larger than " + Http.MAX_BODY_BYTES + " bytes on its own"));
        assertEquals(0, count(host.warnings, "Could not read the order page"));
    }

    @Test
    void aPendingClaimIsRetriedForTheShopItWasClaimedForAfterShopIdChanges() throws IOException {
        File file = file("shop-switch.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Alex", "give {player} diamond"));
        AtomicReference<String> current = new AtomicReference<>("shop_a");
        AtomicBoolean lost = new AtomicBoolean(false);
        List<String> claimedFor = Collections.synchronizedList(new ArrayList<String>());
        DeliveryEngine.Api api = new Wrapped(shop) {
            @Override
            public OrderPage fetch(String cursor, int limit) throws Exception {
                if (!"shop_a".equals(current.get())) return new OrderPage(new ArrayList<JsonObject>(), null);
                return shop.fetch(cursor, limit);
            }

            @Override
            public String shop() {
                return current.get();
            }

            @Override
            public ClaimResult claim(String shopId, String orderId, String claimToken) throws Exception {
                String target = shopId == null ? current.get() : shopId;
                claimedFor.add(target);
                if (!"shop_a".equals(target)) return ClaimResult.parse(404, "{\"error\":true,\"message\":\"Order not found\"}");
                ClaimResult result = shop.claim(orderId, claimToken);
                if (lost.compareAndSet(false, true)) throw new java.net.SocketTimeoutException("Read timed out");
                return result;
            }
        };
        FakeHost host = new FakeHost();
        host.online.add("Alex");
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(api, host, journal, true);
        engine.poll();
        host.drain();
        assertTrue(shop.delivered.get("order_1"));
        assertEquals("shop_a", open(file).get("order_1").shop);
        assertEquals(DeliveryJournal.State.PENDING, open(file).get("order_1").state);

        current.set("shop_b");
        engine.stop();
        FakeHost restarted = new FakeHost();
        restarted.online.add("Alex");
        DeliveryEngine next = engine(api, restarted, open(file), true);
        next.poll();
        restarted.drain();
        assertEquals(Arrays.asList("shop_a", "shop_a"), claimedFor);
        assertEquals(Collections.singletonList("give Alex diamond"), restarted.dispatched);
        assertEquals(0, open(file).size());
        assertEquals(0, count(restarted.warnings, "was not claimed"));
    }

    private static final class DisputingQuickshop implements DeliveryEngine.Api {
        final FakeShop shop;
        final Set<String> disputed = new HashSet<>();
        final AtomicBoolean loseNext = new AtomicBoolean(false);

        DisputingQuickshop(FakeShop shop) {
            this.shop = shop;
        }

        @Override
        public OrderPage fetch(String cursor) {
            return fetch(cursor, 50);
        }

        @Override
        public synchronized OrderPage fetch(String cursor, int limit) {
            List<JsonObject> listed = new ArrayList<>();
            for (JsonObject order : shop.fetch(cursor, limit).orders()) {
                if (!disputed.contains(order.get("id").getAsString())) listed.add(order);
            }
            return new OrderPage(listed, null);
        }

        @Override
        public ClaimResult claim(String orderId) throws Exception {
            return claim(orderId, null);
        }

        @Override
        public synchronized ClaimResult claim(String orderId, String claimToken) throws Exception {
            ClaimResult result;
            boolean matching = claimToken != null && claimToken.equals(shop.tokens.get(orderId));
            if (disputed.contains(orderId) && shop.delivered.get(orderId) && matching) {
                shop.delivered.put(orderId, false);
                shop.tokens.remove(orderId);
                result = ClaimResult.parse(409, "{\"error\":true,\"disputed\":true,\"message\":\"Order is held while its payment is disputed\"}");
            } else if (disputed.contains(orderId) && !shop.delivered.get(orderId)) {
                result = ClaimResult.parse(409, "{\"error\":true,\"disputed\":true,\"message\":\"Order is held while its payment is disputed\"}");
            } else {
                result = shop.claim(orderId, claimToken);
            }
            if (loseNext.compareAndSet(true, false)) throw new java.net.SocketTimeoutException("Read timed out");
            return result;
        }
    }

    @Test
    void aCommittedClaimHandedBackDuringADisputeIsDeliveredOnceAfterTheDisputeIsWon() throws IOException {
        File file = file("dispute.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "lp user {player} parent add vip"));
        DisputingQuickshop api = new DisputingQuickshop(shop);
        api.loseNext.set(true);
        FakeHost host = new FakeHost();
        host.online.add("Steve");
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(api, host, journal, true);
        engine.poll();
        host.drain();
        String firstToken = journal.get("order_1").token;
        assertEquals(firstToken, shop.tokens.get("order_1"));
        assertEquals(DeliveryJournal.State.PENDING, journal.get("order_1").state);

        api.disputed.add("order_1");
        engine.poll();
        host.drain();
        assertFalse(shop.delivered.get("order_1"));
        assertEquals(0, open(file).size());
        assertEquals(1, count(host.warnings, "Order order_1 was not claimed: Order is held while its payment is disputed"));
        for (int i = 0; i < 3; i++) {
            engine.poll();
            host.drain();
        }
        assertEquals(Collections.emptyList(), host.dispatched);

        api.disputed.remove("order_1");
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("lp user Steve parent add vip"), host.dispatched);
        assertTrue(shop.delivered.get("order_1"));
        assertFalse(firstToken.equals(shop.tokens.get("order_1")));
        assertEquals(0, open(file).size());
    }

    @Test
    void aClaimAnsweredDisputedWhoseAnswerIsLostIsDeliveredOnceWithTheSameTokenAfterTheDisputeIsWon() throws IOException {
        File file = file("dispute-lost.json");
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        DisputingQuickshop api = new DisputingQuickshop(shop);
        api.loseNext.set(true);
        FakeHost host = new FakeHost();
        host.online.add("Steve");
        DeliveryJournal journal = open(file);
        DeliveryEngine engine = engine(api, host, journal, true);
        engine.poll();
        host.drain();
        String token = journal.get("order_1").token;

        api.disputed.add("order_1");
        api.loseNext.set(true);
        engine.poll();
        host.drain();
        assertFalse(shop.delivered.get("order_1"));
        assertEquals(token, open(file).get("order_1").token);

        api.disputed.remove("order_1");
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(token, shop.tokens.get("order_1"));
        assertEquals(0, open(file).size());
    }
}

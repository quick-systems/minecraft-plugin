package dev.xkotelek.quickshop.delivery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimitTest {
    @TempDir
    Path dir;

    private final AtomicLong nanos = new AtomicLong(1000L);
    private final AtomicLong wall = new AtomicLong(1700000000000L);
    private final Backoff backoff = new Backoff(nanos::get, wall::get, () -> 0.5);

    private void advanceSeconds(long seconds) {
        nanos.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
        wall.addAndGet(TimeUnit.SECONDS.toMillis(seconds));
    }

    private DeliveryJournal journal(String name) throws IOException {
        DeliveryJournal journal = new DeliveryJournal(dir.resolve(name).toFile());
        journal.load();
        return journal;
    }

    private DeliveryEngine engine(DeliveryEngine.Api api, FakeHost host, DeliveryJournal journal, boolean deliverToOffline) {
        return new DeliveryEngine(api, host, journal, new DeliveryEngine.Settings("", deliverToOffline, true), backoff);
    }

    private static long count(List<String> messages, String needle) {
        synchronized (messages) {
            return messages.stream().filter(m -> m.contains(needle)).count();
        }
    }

    private static class Limited implements DeliveryEngine.Api {
        final FakeShop shop;
        final AtomicInteger limitedFetches = new AtomicInteger();
        final AtomicInteger limitedClaims = new AtomicInteger();
        String limitedCursor;
        String retryAfter = "30";
        boolean commitBeforeLimit;
        final List<String> cursors = Collections.synchronizedList(new ArrayList<String>());
        final List<String> tokens = Collections.synchronizedList(new ArrayList<String>());

        Limited(FakeShop shop) {
            this.shop = shop;
        }

        @Override
        public OrderPage fetch(String cursor) throws Exception {
            return fetch(cursor, 50);
        }

        @Override
        public OrderPage fetch(String cursor, int limit) throws Exception {
            cursors.add(cursor);
            boolean here = limitedCursor == null || limitedCursor.equals(cursor);
            if (here && limitedFetches.get() > 0) {
                limitedFetches.decrementAndGet();
                throw new Http.RateLimitedException(retryAfter);
            }
            return shop.fetch(cursor, limit);
        }

        @Override
        public ClaimResult claim(String orderId) throws Exception {
            return claim(orderId, null);
        }

        @Override
        public ClaimResult claim(String orderId, String claimToken) throws Exception {
            tokens.add(claimToken);
            if (limitedClaims.get() > 0) {
                limitedClaims.decrementAndGet();
                if (commitBeforeLimit) shop.claim(orderId, claimToken);
                throw new Http.RateLimitedException(retryAfter);
            }
            return shop.claim(orderId, claimToken);
        }
    }

    @Test
    void aRateLimitedOrderListPausesPollingForRetryAfterThenDeliversOnce() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        Limited api = new Limited(shop);
        api.limitedFetches.set(1);
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(api, host, journal("list.json"), true);

        assertTrue(engine.poll());
        host.drain();
        assertEquals(1, api.cursors.size());
        assertEquals(0, shop.fetches.get());
        assertEquals(Collections.emptyList(), host.dispatched);
        assertEquals(1, count(host.warnings, "HTTP 429"));
        assertEquals(0, count(host.warnings, "Could not read the order page"));

        long expected = 30000 + (long) (0.5 * (1000 + 3000));
        assertEquals(expected, backoff.remainingMs());
        for (int i = 0; i < 3; i++) {
            assertFalse(engine.poll());
            advanceSeconds(10);
        }
        assertEquals(1, api.cursors.size());
        advanceSeconds(3);
        assertTrue(backoff.ready());

        assertTrue(engine.poll());
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(1, shop.claims.get());
        assertEquals(1, count(host.warnings, "HTTP 429"));
    }

    @Test
    void repeated429sWithoutRetryAfterBackOffExponentiallyAndWarnOnlyOnce() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        Limited api = new Limited(shop);
        api.retryAfter = null;
        api.limitedFetches.set(5);
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(api, host, journal("expo.json"), true);

        List<Long> pauses = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            assertTrue(engine.poll());
            host.drain();
            long pause = backoff.remainingMs();
            pauses.add(pause);
            assertFalse(engine.poll());
            advanceSeconds(pause / 1000 + 1);
        }
        assertEquals(Arrays.asList(3750L, 7500L, 15000L, 30000L, 60000L), pauses);
        assertEquals(1, count(host.warnings, "HTTP 429"));
        assertEquals(0, count(host.warnings, "Could not read the order page"));

        assertTrue(engine.poll());
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
    }

    @Test
    void aRateLimitedClaimStaysInTheJournalWithItsTokenAndRunsOnceAfterThePause() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond", "say {player}"));
        Limited api = new Limited(shop);
        api.limitedClaims.set(1);
        FakeHost host = new FakeHost();
        DeliveryJournal journal = journal("claim.json");
        DeliveryEngine engine = engine(api, host, journal, true);

        engine.poll();
        host.drain();
        DeliveryJournal.Entry pending = journal.get("order_1");
        assertNotNull(pending);
        assertEquals(DeliveryJournal.State.PENDING, pending.state);
        assertFalse(shop.delivered.get("order_1"));
        assertEquals(Collections.emptyList(), host.dispatched);
        assertEquals(1, count(host.warnings, "HTTP 429"));
        assertEquals(0, count(host.warnings, "unconfirmed"));

        assertFalse(engine.poll());
        host.drain();
        assertEquals(1, api.tokens.size());

        advanceSeconds(40);
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Arrays.asList("give Steve diamond", "say Steve"), host.dispatched);
        assertEquals(Arrays.asList(pending.token, pending.token), api.tokens);
        assertEquals(0, journal.size());
        assertEquals(1, host.announced.size());
    }

    @Test
    void a429AfterQuickshopCommittedTheClaimIsRetriedWithTheSameTokenAndRunsOnce() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        Limited api = new Limited(shop);
        api.limitedClaims.set(1);
        api.commitBeforeLimit = true;
        FakeHost host = new FakeHost();
        DeliveryJournal journal = journal("committed.json");
        DeliveryEngine engine = engine(api, host, journal, true);

        engine.poll();
        host.drain();
        assertTrue(shop.delivered.get("order_1"));
        assertEquals(Collections.emptyList(), host.dispatched);
        assertEquals(DeliveryJournal.State.PENDING, journal.get("order_1").state);

        advanceSeconds(40);
        for (int i = 0; i < 3; i++) {
            engine.poll();
            host.drain();
        }
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(2, api.tokens.size());
        assertEquals(api.tokens.get(0), api.tokens.get(1));
        assertEquals(0, journal.size());
    }

    @Test
    void aRateLimitedPageKeepsItsPlaceAndNoOrderIsSkippedOrRunTwice() throws IOException {
        FakeShop shop = new FakeShop()
                .add(FakeShop.order("order_1", "Steve", "give {player} 1"))
                .add(FakeShop.order("order_2", "Alex", "give {player} 2"))
                .add(FakeShop.order("order_3", "Herobrine", "give {player} 3"));
        shop.pageSize = 1;
        Limited api = new Limited(shop);
        api.limitedCursor = "order_1";
        api.limitedFetches.set(1);
        FakeHost host = new FakeHost();
        DeliveryEngine engine = engine(api, host, journal("pages.json"), true);

        engine.poll();
        host.drain();
        assertEquals(Arrays.asList(null, "order_1"), api.cursors);
        assertEquals(0, shop.claims.get());
        assertEquals(Collections.emptyList(), host.dispatched);

        advanceSeconds(40);
        api.cursors.clear();
        engine.poll();
        host.drain();
        assertEquals("order_1", api.cursors.get(0));
        for (int i = 0; i < 3; i++) {
            engine.poll();
            host.drain();
        }
        List<String> sorted = new ArrayList<>(host.dispatched);
        Collections.sort(sorted);
        assertEquals(Arrays.asList("give Alex 2", "give Herobrine 3", "give Steve 1"), sorted);
        assertEquals(3, shop.claims.get());
        assertEquals(0, count(host.warnings, "Could not read the order page"));
    }

    @Test
    void aRateLimitedRecheckOfAHeldOrderNeverRunsItBeforeQuickshopConfirms() throws IOException {
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
        Limited api = new Limited(shop);
        FakeHost host = new FakeHost();
        DeliveryJournal journal = journal("held.json");
        host.online.add("Steve");
        DeliveryEngine engine = engine(api, host, journal, false);
        engine.poll();
        host.runMain();
        host.runAsync();
        host.online.remove("Steve");
        host.drain();
        assertEquals(DeliveryJournal.State.READY, journal.get("order_1").state);

        host.online.add("Steve");
        api.limitedClaims.set(1);
        engine.poll();
        host.drain();
        assertEquals(Collections.emptyList(), host.dispatched);
        assertEquals(1, journal.size());
        assertEquals(1, count(host.warnings, "HTTP 429"));
        assertEquals(0, count(host.warnings, "until quickshop confirms"));

        assertFalse(engine.poll());
        advanceSeconds(40);
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(0, journal.size());
        assertEquals(1, shop.claimed.size());
    }

    @Test
    void ordersListedBeforeARateLimitedClaimAreNotClaimedUntilThePauseEnds() throws IOException {
        FakeShop shop = new FakeShop()
                .add(FakeShop.order("order_1", "Steve", "give {player} 1"))
                .add(FakeShop.order("order_2", "Alex", "give {player} 2"));
        Limited api = new Limited(shop);
        api.limitedClaims.set(1);
        FakeHost host = new FakeHost();
        DeliveryJournal journal = journal("burst.json");
        DeliveryEngine engine = engine(api, host, journal, true);

        engine.poll();
        host.runMain();
        assertEquals(2, host.async.size());
        host.drain();
        assertEquals(1, api.tokens.size());
        assertEquals(1, journal.size());
        assertEquals(Collections.emptyList(), host.dispatched);

        advanceSeconds(40);
        for (int i = 0; i < 3; i++) {
            engine.poll();
            host.drain();
        }
        List<String> sorted = new ArrayList<>(host.dispatched);
        Collections.sort(sorted);
        assertEquals(Arrays.asList("give Alex 2", "give Steve 1"), sorted);
        assertEquals(0, journal.size());
    }
}

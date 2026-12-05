package dev.xkotelek.quickshop.delivery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeldOrderRecheckTest {
    @TempDir
    Path dir;

    private DeliveryJournal open(String name) throws IOException {
        DeliveryJournal journal = new DeliveryJournal(dir.resolve(name).toFile());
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

    private static FakeShop shop() {
        return new FakeShop().add(FakeShop.order("order_1", "Steve", "give {player} diamond"));
    }

    private static DeliveryEngine heldAfterClaim(DeliveryEngine.Api api, FakeHost host, DeliveryJournal journal) {
        host.online.add("Steve");
        DeliveryEngine engine = engine(api, host, journal, false);
        engine.poll();
        host.runMain();
        host.runAsync();
        host.online.remove("Steve");
        host.drain();
        assertEquals(Collections.emptyList(), host.dispatched);
        assertEquals(DeliveryJournal.State.READY, journal.get("order_1").state);
        return engine;
    }

    private static DeliveryEngine.Api flaky(FakeShop shop, AtomicBoolean down) {
        return new DeliveryEngine.Api() {
            @Override
            public OrderPage fetch(String cursor) {
                return shop.fetch(cursor);
            }

            @Override
            public OrderPage fetch(String cursor, int limit) {
                return shop.fetch(cursor, limit);
            }

            @Override
            public ClaimResult claim(String orderId) throws Exception {
                return claim(orderId, null);
            }

            @Override
            public ClaimResult claim(String orderId, String claimToken) throws Exception {
                if (down.get()) throw new IOException("connect timed out");
                return shop.claim(orderId, claimToken);
            }
        };
    }

    @Test
    void anOrderDeliveredRightAwayIsClaimedOnlyOnce() throws IOException {
        FakeShop shop = shop();
        FakeHost host = new FakeHost();
        host.online.add("Steve");
        engine(shop, host, open("direct.json"), false).poll();
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(1, shop.claims.get());
    }

    @Test
    void aHeldOrderThatIsStillPaidIsConfirmedWithTheSameTokenBeforeItRuns() throws IOException {
        FakeShop shop = shop();
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open("paid.json");
        DeliveryEngine engine = heldAfterClaim(shop, host, journal);
        String token = shop.tokens.get("order_1");
        assertEquals(1, shop.claims.get());

        engine.poll();
        host.drain();
        assertEquals(1, shop.claims.get());

        host.online.add("Steve");
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(2, shop.claims.get());
        assertEquals(token, shop.tokens.get("order_1"));
        assertEquals(Collections.singletonList("order_1"), shop.claimed);
        assertEquals(0, journal.size());
    }

    @Test
    void aHeldOrderRefundedWhileTheBuyerWasOfflineIsCancelledInsteadOfRun() throws IOException {
        FakeShop shop = shop();
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open("refund.json");
        DeliveryEngine engine = heldAfterClaim(shop, host, journal);
        shop.refunded.add("order_1");

        host.online.add("Steve");
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.emptyList(), host.dispatched);
        assertEquals(Collections.emptyList(), host.announced);
        assertEquals(0, journal.size());
        assertEquals(1, count(host.warnings, "no longer confirms it"));
    }

    @Test
    void aHeldOrderWhosePaymentIsDisputedIsHandedBackAndDeliveredOnceTheDisputeIsWon() throws IOException {
        FakeShop shop = shop();
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open("dispute.json");
        DeliveryEngine engine = heldAfterClaim(shop, host, journal);
        shop.disputed.add("order_1");

        host.online.add("Steve");
        engine.poll();
        host.drain();
        assertEquals(Collections.emptyList(), host.dispatched);
        assertEquals(0, journal.size());
        assertFalse(shop.delivered.get("order_1"));

        engine.poll();
        host.drain();
        assertEquals(Collections.emptyList(), host.dispatched);

        shop.disputed.remove("order_1");
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertTrue(shop.delivered.get("order_1"));
        assertEquals(0, journal.size());
    }

    @Test
    void aRecheckThatCannotReachQuickshopKeepsTheOrderWaitingWithoutRunningIt() throws IOException {
        FakeShop shop = shop();
        AtomicBoolean down = new AtomicBoolean(false);
        FakeHost host = new FakeHost();
        DeliveryJournal journal = open("offline-api.json");
        DeliveryEngine engine = heldAfterClaim(flaky(shop, down), host, journal);

        down.set(true);
        host.online.add("Steve");
        engine.poll();
        host.drain();
        engine.poll();
        host.drain();
        assertEquals(Collections.emptyList(), host.dispatched);
        assertEquals(1, journal.size());
        assertEquals(1, count(host.warnings, "until quickshop confirms it is still paid"));

        down.set(false);
        engine.poll();
        host.drain();
        assertEquals(Collections.singletonList("give Steve diamond"), host.dispatched);
        assertEquals(0, journal.size());
    }

    @Test
    void aJournaledOrderRefundedBeforeARestartIsNotReplayed() throws IOException {
        FakeShop shop = shop();
        File file = dir.resolve("restart.json").toFile();
        FakeHost first = new FakeHost();
        first.online.add("Steve");
        DeliveryJournal journal = new DeliveryJournal(file);
        journal.load();
        engine(shop, first, journal, true).poll();
        first.runMain();
        first.runAsync();
        first.main.clear();
        assertEquals(DeliveryJournal.State.READY, journal.get("order_1").state);

        shop.refunded.add("order_1");
        FakeHost restarted = new FakeHost();
        DeliveryJournal reopened = new DeliveryJournal(file);
        reopened.load();
        assertEquals(0, engine(shop, restarted, reopened, true).replayJournal());
        restarted.drain();
        assertEquals(Collections.emptyList(), restarted.dispatched);
        assertEquals(0, reopened.size());
        assertEquals(1, count(restarted.warnings, "Order was refunded"));
    }
}

package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class DeliveryEngine {
    public static final int MAX_PAGES = 10;
    public static final int RECENT_LIMIT = 4096;
    public static final int COMMANDS_PER_TICK = 50;

    public interface Api {
        OrderPage fetch(String cursor) throws Exception;

        default OrderPage fetch(String cursor, int limit) throws Exception {
            return fetch(cursor);
        }

        ClaimResult claim(String orderId) throws Exception;

        default ClaimResult claim(String orderId, String claimToken) throws Exception {
            return claim(orderId);
        }

        default String shop() {
            return null;
        }

        default ClaimResult claim(String shopId, String orderId, String claimToken) throws Exception {
            return claim(orderId, claimToken);
        }

        // Tells quickshop that a command of a claimed order failed. Returns the HTTP status, or 0
        // when the API has no such call. Only informs the shop owner, the claim is not touched.
        default int reportFailure(String shopId, String orderId, String error) throws Exception {
            return 0;
        }

        // The same report with the claim token of the order (or of its part), so quickshop can trust that it comes
        // from the server that claimed it and turn the claimed order back into a failed one.
        default int reportFailure(String shopId, String orderId, String claimToken, String error) throws Exception {
            return reportFailure(shopId, orderId, error);
        }
    }

    public interface Host {
        void runMain(Runnable task);

        void runAsync(Runnable task);

        boolean isOnline(String nickname);

        boolean dispatch(String command);

        // Runs a command and returns null when it worked, or a short reason when it failed. A host that can read
        // the command's feedback overrides this; the default only knows what dispatch() returns.
        default String execute(String command) {
            return dispatch(command) ? null : "failed or is unknown";
        }

        void announce(String nickname, String item, boolean broadcast);

        void info(String message);

        void warn(String message);

        void debug(String message);
    }

    public static final class Settings {
        public final String serverIp;
        public final boolean deliverToOffline;
        public final boolean broadcast;

        public Settings(String serverIp, boolean deliverToOffline, boolean broadcast) {
            this.serverIp = serverIp == null ? "" : serverIp.trim();
            this.deliverToOffline = deliverToOffline;
            this.broadcast = broadcast;
        }
    }

    private final Api api;
    private final Host host;
    private final DeliveryJournal journal;
    private final Backoff backoff;
    private volatile Settings settings;

    private final AtomicBoolean polling = new AtomicBoolean(false);
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<String> queued = Collections.synchronizedSet(new LinkedHashSet<String>());
    private final Map<String, Integer> ran = new ConcurrentHashMap<>();
    private final AtomicBoolean runnerScheduled = new AtomicBoolean(false);
    private final AtomicInteger claiming = new AtomicInteger();
    private final Object idle = new Object();
    // The poll during which an order was last claimed or finished here. A list read by that poll may still show the
    // order, a later one shows it only when quickshop hands it out again because the seller retried it.
    private final Map<String, Long> settled = boundedMap(RECENT_LIMIT);
    private final AtomicLong polls = new AtomicLong();
    private final Set<String> reported = bounded(RECENT_LIMIT);
    private final Set<String> failedPages = bounded(RECENT_LIMIT);
    private final AtomicBoolean journalFullReported = new AtomicBoolean(false);
    private final AtomicBoolean legacyReported = new AtomicBoolean(false);
    private final AtomicBoolean legacyListReported = new AtomicBoolean(false);
    private final AtomicBoolean legacyBlockedReported = new AtomicBoolean(false);
    private final AtomicBoolean truncatedReported = new AtomicBoolean(false);
    private final Set<String> failuresReported = bounded(RECENT_LIMIT);
    private final Set<String> failedOrders = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean failEndpointMissing = new AtomicBoolean(false);
    private final Set<String> forced = ConcurrentHashMap.newKeySet();
    private final Set<String> confirmed = ConcurrentHashMap.newKeySet();
    private final Object room = new Object();
    private volatile String resume;

    private final OrderPager.Reporter pages = new OrderPager.Reporter() {
        @Override
        public void failed(String cursor, int limit, Exception error, boolean retrying) {
            if (slowingDown(error)) return;
            String where = cursor == null ? "at the start of the queue" : "after cursor " + cursor;
            if (retrying) {
                reportPage(pageKey(cursor), "Could not read the order page " + where + " with " + limit + " orders ("
                        + error.getMessage() + "), trying smaller pages.");
            } else {
                reportPage("stuck|" + pageKey(cursor), "Could not read the order page " + where + " (" + error.getMessage()
                        + "). The orders after it wait for the next poll.");
            }
        }

        @Override
        public void recovered(String cursor) {
            failedPages.remove(pageKey(cursor));
            failedPages.remove("stuck|" + pageKey(cursor));
        }
    };

    public DeliveryEngine(Api api, Host host, DeliveryJournal journal, Settings settings) {
        this(api, host, journal, settings, new Backoff());
    }

    public DeliveryEngine(Api api, Host host, DeliveryJournal journal, Settings settings, Backoff backoff) {
        this.api = api;
        this.host = host;
        this.journal = journal;
        this.settings = settings;
        this.backoff = backoff;
    }

    public void updateSettings(Settings settings) {
        this.settings = settings;
    }

    public boolean isPolling() {
        return polling.get();
    }

    public boolean isInFlight(String orderId) {
        return inFlight.contains(orderId);
    }

    public int claimsInFlight() {
        return claiming.get();
    }

    public void stop() {
        stop(0);
    }

    public void stop(long waitMs) {
        stopped.set(true);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, waitMs));
        synchronized (idle) {
            while (claiming.get() > 0) {
                long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (left <= 0) break;
                try {
                    idle.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        journal.close();
    }

    public boolean poll() {
        if (stopped.get()) return false;
        long wait = backoff.remainingMs();
        if (wait > 0) {
            host.debug("quickshop asked this server to slow down, polling resumes in " + seconds(wait) + " seconds.");
            return false;
        }
        if (!polling.compareAndSet(false, true)) {
            host.debug("The previous poll is still running, skipping this one.");
            return false;
        }
        polls.incrementAndGet();
        boolean handedOff = false;
        try {
            requeueJournal(true);
            OrderPager.Batch batch = OrderPager.collect(this::fetchPage, MAX_PAGES, resume, pages);
            if (batch.failure == null) {
                resume = batch.resume;
            } else if (slowingDown(batch.failure)) {
                resume = batch.failedAt;
                if (batch.failure instanceof Http.RateLimitedException) rateLimited((Http.RateLimitedException) batch.failure);
            } else {
                resume = null;
            }
            reportLegacy(batch);
            final List<JsonObject> fresh = new ArrayList<>();
            for (JsonObject order : batch.orders) {
                String id = Json.string(order, "id", null);
                if (id != null && !known(id)) fresh.add(order);
            }
            final boolean legacyFull = batch.legacy && fresh.size() == batch.orders.size()
                    && (batch.truncated || batch.orders.size() >= OrderPager.LIMITS[0]);
            if (!fresh.isEmpty() && !stopped.get()) {
                host.runMain(() -> {
                    try {
                        apply(fresh, legacyFull);
                    } finally {
                        polling.set(false);
                    }
                });
                handedOff = true;
            }
        } catch (Exception e) {
            host.debug("Could not fetch orders: " + e.getMessage());
        } finally {
            if (!handedOff) polling.set(false);
        }
        return true;
    }

    private OrderPage fetchPage(String cursor, int limit) throws Exception {
        if (!backoff.ready()) throw new Waiting();
        OrderPage page = api.fetch(cursor, limit);
        backoff.success();
        return page;
    }

    private static final class Waiting extends IOException {
        Waiting() {
            super("waiting for quickshop's rate limit");
        }
    }

    private static boolean slowingDown(Exception e) {
        return e instanceof Http.RateLimitedException || e instanceof Waiting;
    }

    private void rateLimited(Http.RateLimitedException e) {
        Backoff.Pause pause = backoff.limited(e.retryAfter);
        String message = "quickshop answered HTTP 429 (too many requests), so this server pauses its quickshop requests for "
                + seconds(pause.delayMs) + " seconds" + (pause.fromHeader ? " as quickshop asked" : "")
                + ". No order is skipped or run twice: orders wait in quickshop or in the delivery journal until then."
                + " All servers of one shop share the limit. This is logged at most once an hour.";
        if (pause.warn) {
            host.warn(message);
        } else {
            host.debug(message);
        }
    }

    private static long seconds(long ms) {
        return (ms + 999) / 1000;
    }

    private void reportLegacy(OrderPager.Batch batch) {
        if (batch.legacy && legacyListReported.compareAndSet(false, true)) {
            host.warn("quickshop sent the order list without a cursor, so it runs an older version. It lists only the oldest "
                    + OrderPager.LIMITS[0] + " undelivered orders, so orders this plugin cannot deliver can hide newer ones until quickshop is updated.");
        }
        if (!batch.truncated) {
            truncatedReported.set(false);
            return;
        }
        if (!truncatedReported.compareAndSet(false, true)) return;
        if (batch.orders.isEmpty()) {
            host.warn("The oldest undelivered order from quickshop is larger than " + Http.MAX_BODY_BYTES + " bytes on its own and cannot be read."
                    + " Deliver it by hand and mark it delivered in quickshop, or update quickshop. Newer orders wait behind it.");
        } else {
            host.warn("The order list from quickshop is larger than " + Http.MAX_BODY_BYTES + " bytes because quickshop runs an older version without page limits. Only the first "
                    + batch.orders.size() + " orders were read, the others wait until these are delivered.");
        }
    }

    private static String pageKey(String cursor) {
        return cursor == null ? "start" : "cursor|" + cursor;
    }

    private void reportPage(String key, String message) {
        if (failedPages.add(key)) {
            host.warn(message);
        } else {
            host.debug(message);
        }
    }

    private boolean known(String id) {
        return inFlight.contains(id) || settledInThisPoll(id) || journal.contains(id);
    }

    private boolean settledInThisPoll(String id) {
        Long poll = settled.get(id);
        return poll != null && poll >= polls.get();
    }

    private void settledNow(String id) {
        settled.put(id, polls.get());
    }

    private void apply(List<JsonObject> orders, boolean legacyFull) {
        Settings current = settings;
        int blocked = 0;
        for (JsonObject raw : orders) {
            if (stopped.get() || !backoff.ready()) return;
            String id = Json.string(raw, "id", null);
            try {
                if (id == null || known(id)) continue;
                DeliveryJournal.Entry order = prepare(id, raw, current);
                if (order == null) {
                    blocked++;
                    continue;
                }
                if (!current.deliverToOffline && !host.isOnline(order.nickname)) {
                    host.debug("Holding order " + id + ", " + order.nickname + " is offline.");
                    blocked++;
                    continue;
                }
                if (occupied() >= DeliveryJournal.MAX_ENTRIES) {
                    if (!makeRoom(order)) journalFull();
                    return;
                }
                inFlight.add(id);
                try {
                    host.runAsync(() -> claimFresh(order));
                } catch (RuntimeException e) {
                    inFlight.remove(id);
                    throw e;
                }
            } catch (RuntimeException e) {
                host.warn("Could not process order " + id + ": " + e);
            }
        }
        if (!legacyFull || blocked < orders.size()) {
            legacyBlockedReported.set(false);
        } else if (legacyBlockedReported.compareAndSet(false, true)) {
            host.warn("quickshop runs an older version that lists only the oldest undelivered orders, and none of the " + orders.size()
                    + " it sent can be delivered now (they are skipped or their buyers are offline). Newer orders stay hidden until quickshop is updated or these orders are delivered by hand.");
        }
    }

    private int occupied() {
        Set<String> busy = new HashSet<>(inFlight);
        int total = busy.size();
        for (DeliveryJournal.Entry entry : journal.entries()) {
            if (!busy.contains(entry.id)) total++;
        }
        return total;
    }

    // Only when the journal holds nothing but orders waiting for their buyers: deliver the
    // oldest of them, just enough for the new order to fit.
    private boolean makeRoom(DeliveryJournal.Entry order) {
        synchronized (room) {
            Set<String> listed = new HashSet<>();
            List<DeliveryJournal.Entry> parked = new ArrayList<>();
            for (DeliveryJournal.Entry entry : journal.entries()) {
                if (entry.state != DeliveryJournal.State.READY || inFlight.contains(entry.id)) return false;
                listed.add(entry.id);
                parked.add(entry);
            }
            for (String id : new ArrayList<>(inFlight)) {
                if (!id.equals(order.id) && !listed.contains(id)) return false;
            }
            List<Long> kept = new ArrayList<>();
            for (DeliveryJournal.Entry entry : parked) kept.add(DeliveryJournal.bytes(entry));
            kept.add(DeliveryJournal.bytes(order));
            int release = 0;
            while (kept.size() > DeliveryJournal.MAX_ENTRIES || DeliveryJournal.journalBytes(kept) > DeliveryJournal.MAX_BYTES) {
                if (release >= parked.size()) return false;
                kept.remove(0);
                release++;
            }
            for (int i = 0; i < release; i++) {
                if (!releaseHeld(parked.get(i))) return false;
            }
            return true;
        }
    }

    private boolean releaseHeld(DeliveryJournal.Entry entry) {
        if (!inFlight.add(entry.id)) return false;
        forced.add(entry.id);
        host.warn("The delivery journal is full of orders held for offline buyers. Order " + entry.id
                + (entry.nickname == null ? "" : " for " + entry.nickname) + " is delivered now so that new orders are not blocked.");
        if (enqueue(entry.id)) return true;
        forced.remove(entry.id);
        inFlight.remove(entry.id);
        return false;
    }

    private void journalFull() {
        if (journalFullReported.compareAndSet(false, true)) {
            host.warn("The delivery journal is full, new orders wait until it drains.");
        }
    }

    private DeliveryJournal.Entry prepare(String id, JsonObject raw, Settings current) {
        String server = Json.string(raw, "server", "");
        if (!current.serverIp.isEmpty() && !server.isEmpty() && !server.equals(current.serverIp)) {
            reportOnce(id, "Order " + id + " is routed to server " + server + ", not " + current.serverIp + ". Skipping it.");
            return null;
        }
        if (Json.isTrue(raw, "oversized")) {
            reportOnce(id, "Order " + id + " is too large for the plugin API. It is left undelivered, deliver it by hand.");
            return null;
        }
        String nickname = Json.string(raw, "nickname", "");
        if (!Nicknames.isValid(nickname)) {
            reportOnce(id, "Order " + id + " has an invalid or missing nickname. It is left undelivered.");
            return null;
        }
        List<String> commands;
        try {
            commands = OrderCommands.extract(raw.get("actions"), nickname);
        } catch (OrderCommands.InvalidOrderException e) {
            reportOnce(id, "Order " + id + " has unreadable actions (" + e.getMessage() + "). It is left undelivered.");
            return null;
        }
        String item = Json.string(raw, "product", "unknown product");
        DeliveryJournal.Entry entry = new DeliveryJournal.Entry(id, DeliveryJournal.State.PENDING, UUID.randomUUID().toString(), nickname, item,
                current.broadcast, commands, 0, api.shop());
        if (!DeliveryJournal.fits(entry)) {
            reportOnce(id, "Order " + id + " is too large for the delivery journal (" + DeliveryJournal.MAX_BYTES + " bytes). It is left undelivered, deliver it by hand.");
            return null;
        }
        return entry;
    }

    private void reportOnce(String id, String message) {
        if (reported.add(id)) host.warn(message);
    }

    private void claimFresh(DeliveryJournal.Entry order) {
        claiming.incrementAndGet();
        boolean handedOff = false;
        try {
            if (stopped.get()) return;
            if (!backoff.ready()) {
                host.debug("Order " + order.id + " is not claimed while quickshop's rate limit lasts. It stays undelivered in quickshop and is listed again.");
                return;
            }
            // The token is on disk before the claim is sent. If the answer is lost, the retry
            // with the same token is answered "claimed" again instead of "already delivered".
            DeliveryJournal.Entry stored;
            try {
                stored = journal.addPending(order);
            } catch (DeliveryJournal.FullException e) {
                if (!makeRoom(order)) journalFull();
                return;
            } catch (IOException e) {
                host.warn("Could not write order " + order.id + " to the delivery journal, it is not claimed: " + e.getMessage());
                return;
            }
            if (stored == null) return;
            journalFullReported.set(false);
            handedOff = stored.state == DeliveryJournal.State.READY ? enqueue(stored.id) : settle(stored);
        } finally {
            if (!handedOff) inFlight.remove(order.id);
            claimDone();
        }
    }

    private void retryPending(DeliveryJournal.Entry entry) {
        claiming.incrementAndGet();
        boolean handedOff = false;
        try {
            if (stopped.get()) return;
            host.debug("Retrying the claim of order " + entry.id + " from the delivery journal.");
            handedOff = settle(entry);
        } finally {
            if (!handedOff) inFlight.remove(entry.id);
            claimDone();
        }
    }

    private void claimDone() {
        if (claiming.decrementAndGet() == 0) {
            synchronized (idle) {
                idle.notifyAll();
            }
        }
    }

    private boolean settle(DeliveryJournal.Entry entry) {
        if (!backoff.ready()) {
            host.debug("The claim of order " + entry.id + " waits for quickshop's rate limit. It stays in the delivery journal and is retried with the same claim token.");
            return false;
        }
        ClaimResult result;
        try {
            result = api.claim(entry.shop, entry.id, entry.token);
        } catch (Http.RateLimitedException e) {
            rateLimited(e);
            host.debug("The claim of order " + entry.id + " was rate limited. It stays in the delivery journal and is retried with the same claim token.");
            return false;
        } catch (Exception e) {
            unconfirmed(entry.id, e.getMessage());
            return false;
        }
        backoff.success();
        if (!result.settled()) {
            unconfirmed(entry.id, result.message());
            return false;
        }
        if (result.outcome() == ClaimResult.Outcome.ALREADY_DELIVERED) {
            settledNow(entry.id);
            forget(entry.id);
            host.debug("Order " + entry.id + " was already delivered elsewhere, skipping it.");
            return false;
        }
        if (!result.claimed()) {
            host.warn("Order " + entry.id + " was not claimed: " + result.message());
            forget(entry.id);
            settled.remove(entry.id);
            return false;
        }
        if (result.legacy() && legacyReported.compareAndSet(false, true)) {
            host.warn("quickshop confirmed the claim of order " + entry.id + " without a claim token, so it runs an older version."
                    + " Orders are delivered, but until quickshop is updated two servers that poll the same shop may both run an order.");
        }
        settledNow(entry.id);
        try {
            journal.markReady(entry.id);
        } catch (IOException e) {
            host.warn("Order " + entry.id + " is claimed but the delivery journal could not record it, the claim is retried with the same token: " + e.getMessage());
            return false;
        }
        confirmed.add(entry.id);
        if (enqueue(entry.id)) return true;
        confirmed.remove(entry.id);
        return false;
    }

    private void reconfirm(DeliveryJournal.Entry entry, boolean force) {
        claiming.incrementAndGet();
        boolean handedOff = false;
        try {
            if (stopped.get()) return;
            handedOff = recheck(entry, force);
        } finally {
            if (!handedOff) inFlight.remove(entry.id);
            claimDone();
        }
    }

    private boolean recheck(DeliveryJournal.Entry entry, boolean force) {
        if (!backoff.ready()) {
            host.debug("Order " + entry.id + " waits in the delivery journal for quickshop's rate limit before it is confirmed.");
            return false;
        }
        ClaimResult result;
        try {
            result = api.claim(entry.shop, entry.id, entry.token);
        } catch (Http.RateLimitedException e) {
            rateLimited(e);
            host.debug("Confirming order " + entry.id + " was rate limited. It waits in the delivery journal and its commands do not run before quickshop confirms it.");
            return false;
        } catch (Exception e) {
            unrechecked(entry.id, e.getMessage());
            return false;
        }
        backoff.success();
        if (!result.settled()) {
            unrechecked(entry.id, result.message());
            return false;
        }
        reported.remove("recheck|" + entry.id);
        if (result.outcome() == ClaimResult.Outcome.ALREADY_DELIVERED) {
            settledNow(entry.id);
            forget(entry.id);
            host.warn("Order " + entry.id + " waited in the delivery journal, but quickshop now says another claim delivered it, so its commands do not run here."
                    + " If nobody delivered it, deliver it by hand.");
            return false;
        }
        if (!result.claimed()) {
            settled.remove(entry.id);
            forget(entry.id);
            host.warn("Order " + entry.id + " waited in the delivery journal, but quickshop no longer confirms it (" + result.message()
                    + "), so it is cancelled and its commands do not run.");
            return false;
        }
        confirmed.add(entry.id);
        if (force) forced.add(entry.id);
        if (enqueue(entry.id)) return true;
        confirmed.remove(entry.id);
        forced.remove(entry.id);
        return false;
    }

    private void recheckLater(DeliveryJournal.Entry entry, boolean force) {
        if (!inFlight.add(entry.id)) return;
        try {
            host.runAsync(() -> reconfirm(entry, force));
        } catch (RuntimeException e) {
            inFlight.remove(entry.id);
            host.debug("Could not confirm order " + entry.id + " with quickshop: " + e);
        }
    }

    private void unrechecked(String id, String reason) {
        String message = "Order " + id + " waits in the delivery journal until quickshop confirms it is still paid (" + reason + "). Its commands do not run before that.";
        if (reported.add("recheck|" + id)) {
            host.warn(message);
        } else {
            host.debug(message);
        }
    }

    private void unconfirmed(String id, String reason) {
        String message = "The claim of order " + id + " is unconfirmed (" + reason + "). It stays in the delivery journal and is retried with the same claim token.";
        if (reported.add("unconfirmed|" + id)) {
            host.warn(message);
        } else {
            host.debug(message);
        }
    }

    private boolean enqueue(String id) {
        queued.add(id);
        try {
            scheduleRunner();
            return true;
        } catch (RuntimeException e) {
            queued.remove(id);
            host.warn("Order " + id + " is claimed but could not be scheduled, it stays in the delivery journal: " + e);
            return false;
        }
    }

    private void scheduleRunner() {
        if (!runnerScheduled.compareAndSet(false, true)) return;
        try {
            host.runMain(this::runQueued);
        } catch (RuntimeException e) {
            runnerScheduled.set(false);
            throw e;
        }
    }

    private String firstQueued() {
        synchronized (queued) {
            Iterator<String> it = queued.iterator();
            return it.hasNext() ? it.next() : null;
        }
    }

    private void release(String id) {
        ran.remove(id);
        queued.remove(id);
        forced.remove(id);
        confirmed.remove(id);
        inFlight.remove(id);
    }

    private void dropQueued() {
        synchronized (queued) {
            for (String id : queued) {
                ran.remove(id);
                forced.remove(id);
                confirmed.remove(id);
                inFlight.remove(id);
            }
            queued.clear();
        }
    }

    private static boolean held(DeliveryJournal.Entry entry, Settings current) {
        return !current.deliverToOffline && entry.nickname != null && !entry.nickname.isEmpty() && !entry.begun();
    }

    // An order that waited in the journal is claimed again before it runs, since it may
    // have been refunded or disputed in the meantime.
    private boolean unconfirmedHold(DeliveryJournal.Entry entry, int done) {
        return done == 0 && entry.token != null && !confirmed.contains(entry.id);
    }

    private boolean waiting(DeliveryJournal.Entry entry, Settings current) {
        return held(entry, current) && !host.isOnline(entry.nickname);
    }

    private void runQueued() {
        runnerScheduled.set(false);
        Settings current = settings;
        int budget = COMMANDS_PER_TICK;
        List<DeliveryJournal.Entry> finished = new ArrayList<>();
        try {
            while (budget > 0 && !stopped.get()) {
                String id = firstQueued();
                if (id == null) break;
                DeliveryJournal.Entry entry = journal.get(id);
                if (entry == null || entry.state != DeliveryJournal.State.READY) {
                    release(id);
                    continue;
                }
                Integer already = ran.get(id);
                int done = Math.max(entry.done, already == null ? 0 : already);
                if (entry.started > done) done = interrupted(entry, done);
                if (done == 0 && !forced.contains(id) && waiting(entry, current)) {
                    host.debug("Order " + id + " waits until " + entry.nickname + " is online.");
                    release(id);
                    continue;
                }
                if (unconfirmedHold(entry, done)) {
                    boolean force = forced.contains(id);
                    release(id);
                    recheckLater(entry, force);
                    continue;
                }
                if (entry.nickname == null && !current.deliverToOffline) {
                    reportOnce(id, "Order " + id + " in the delivery journal has no nickname (written by an older version), it runs without the online check.");
                }
                int total = entry.commands.size();
                int start = done;
                while (done < total && budget > 0 && !stopped.get()) {
                    mark(id, done + 1);
                    runCommand(entry, done);
                    done++;
                    budget--;
                    ran.put(id, done);
                    checkpoint(id, done);
                }
                if (done < total) break;
                if (done == start) budget--;
                queued.remove(id);
                finished.add(entry);
            }
        } finally {
            finish(finished);
        }
        if (stopped.get() || queued.isEmpty()) return;
        try {
            scheduleRunner();
        } catch (RuntimeException e) {
            host.warn("Could not schedule the next delivery step, the remaining orders stay in the delivery journal: " + e);
            dropQueued();
        }
    }

    private void runCommand(DeliveryJournal.Entry entry, int index) {
        List<String> commands = entry.commands;
        String command = commands.get(index);
        String step = "Command " + (index + 1) + "/" + commands.size();
        String label = step + " of order " + entry.id;
        try {
            String failure = host.execute(command);
            if (failure != null) {
                host.warn(label + " " + failure + ": " + command);
                failedOrders.add(entry.id);
                reportFailure(entry, step + " " + failure + ": " + command);
            }
        } catch (RuntimeException e) {
            host.warn(label + " threw " + e + ": " + command);
            failedOrders.add(entry.id);
            reportFailure(entry, step + " threw " + e + ": " + command);
        }
    }

    // Fire and forget on the async thread, at most once per order and run. Nothing here can
    // throw into the delivery or hold up the next poll, and a failed report is never retried.
    private void reportFailure(DeliveryJournal.Entry entry, String error) {
        if (!failuresReported.add(entry.id)) return;
        try {
            host.runAsync(() -> sendFailure(entry.shop, entry.id, entry.token, error));
        } catch (RuntimeException e) {
            host.debug("Could not report the failed command of order " + entry.id + " to quickshop: " + e);
        }
    }

    private void sendFailure(String shop, String id, String token, String error) {
        try {
            int status = api.reportFailure(shop, id, token, error);
            if (status == 404) {
                if (failEndpointMissing.compareAndSet(false, true)) {
                    host.debug("quickshop answered 404 to the failure report of order " + id + ", it may run an older version without failure reports.");
                }
            } else if (status == Http.TOO_MANY_REQUESTS) {
                host.debug("The failure report of order " + id + " was rate limited by quickshop and is not sent again.");
            } else if (status != 0 && status != 200 && status != 409) {
                host.debug("quickshop answered " + status + " to the failure report of order " + id + ".");
            }
        } catch (Exception e) {
            host.debug("Could not report the failed command of order " + id + " to quickshop: " + e);
        }
    }

    // A command whose dispatch began before a crash may or may not have taken effect. It is never run
    // again, so a crash cannot deliver it twice; the owner is told exactly which command to check.
    private int interrupted(DeliveryJournal.Entry entry, int done) {
        for (int index = done; index < entry.started; index++) {
            host.warn("Command " + (index + 1) + "/" + entry.commands.size() + " of order " + entry.id
                    + " was running when the server stopped, so it may or may not have taken effect. It is not run again,"
                    + " so the order cannot be delivered twice. Check it and run it by hand if it did not: " + entry.commands.get(index));
        }
        ran.put(entry.id, entry.started);
        checkpoint(entry.id, entry.started);
        return entry.started;
    }

    private void mark(String id, int count) {
        try {
            journal.started(id, count);
        } catch (IOException e) {
            reportOnce("started|" + id, "Could not record in the delivery journal that order " + id + " started a command, a crash right now could run it again: " + e.getMessage());
        }
    }

    private void checkpoint(String id, int done) {
        try {
            journal.progress(id, done);
        } catch (IOException e) {
            reportOnce("progress|" + id, "Could not record the progress of order " + id + " in the delivery journal, a restart may run its finished commands again: " + e.getMessage());
        }
    }

    private void finish(List<DeliveryJournal.Entry> finished) {
        if (finished.isEmpty()) return;
        List<String> ids = new ArrayList<>();
        for (DeliveryJournal.Entry entry : finished) {
            // A failed command leaves the order failed in quickshop, so the buyer is not told it was bought.
            boolean failed = failedOrders.remove(entry.id);
            failuresReported.remove(entry.id);
            if (failed) {
                host.warn("Order " + entry.id + " finished with a failed command, so the bought message is not sent."
                        + " quickshop shows the error, and the seller can retry the order or mark it delivered.");
            } else {
                host.debug("Order " + entry.id + " delivered (" + entry.commands.size() + " commands).");
            }
            if (!failed && entry.nickname != null && !entry.nickname.isEmpty()) {
                try {
                    host.announce(entry.nickname, entry.product == null ? "unknown product" : entry.product, entry.broadcast);
                } catch (RuntimeException e) {
                    host.warn("Could not send the bought message for order " + entry.id + ": " + e);
                }
            }
            settledNow(entry.id);
            ids.add(entry.id);
        }
        try {
            journal.removeAll(ids);
        } catch (IOException e) {
            host.warn("Could not remove " + ids.size() + " delivered orders from the delivery journal, they may run again on the next start: " + e.getMessage());
        }
        for (String id : ids) release(id);
    }

    private void forget(String id) {
        try {
            journal.remove(id);
        } catch (IOException e) {
            host.warn("Could not remove order " + id + " from the delivery journal, it may run again on the next start: " + e.getMessage());
        }
    }

    private int requeueJournal(boolean schedule) {
        Settings current = settings;
        int ready = 0;
        for (DeliveryJournal.Entry entry : journal.entries()) {
            if (stopped.get()) break;
            if (!inFlight.add(entry.id)) continue;
            settledNow(entry.id);
            if (entry.state == DeliveryJournal.State.PENDING) {
                try {
                    host.runAsync(() -> retryPending(entry));
                } catch (RuntimeException e) {
                    inFlight.remove(entry.id);
                    host.debug("Could not retry the claim of order " + entry.id + ": " + e);
                }
                continue;
            }
            if (waiting(entry, current)) {
                inFlight.remove(entry.id);
                if (reported.add("hold|" + entry.id)) {
                    host.info("Order " + entry.id + " from the delivery journal waits until " + entry.nickname + " is online.");
                }
                continue;
            }
            if (unconfirmedHold(entry, entry.started)) {
                host.info("Confirming order " + entry.id + " left in the delivery journal with quickshop before its " + entry.commands.size() + " commands run.");
                try {
                    host.runAsync(() -> reconfirm(entry, false));
                } catch (RuntimeException e) {
                    inFlight.remove(entry.id);
                    host.debug("Could not confirm order " + entry.id + " with quickshop: " + e);
                }
                continue;
            }
            host.info("Delivering order " + entry.id + " left in the delivery journal (" + entry.commands.size() + " commands"
                    + (entry.done > 0 ? ", " + entry.done + " already ran" : "")
                    + (entry.started > entry.done ? ", " + (entry.started - entry.done) + " interrupted" : "") + ").");
            queued.add(entry.id);
            ready++;
        }
        if (schedule && ready > 0) {
            try {
                scheduleRunner();
            } catch (RuntimeException e) {
                host.debug("Could not schedule the delivery journal: " + e);
                dropQueued();
            }
        }
        return ready;
    }

    public int replayJournal() {
        int ready = requeueJournal(false);
        if (ready > 0) runQueued();
        return ready;
    }

    private static Set<String> bounded(final int limit) {
        return Collections.newSetFromMap(DeliveryEngine.<Boolean>boundedMap(limit));
    }

    private static <T> Map<String, T> boundedMap(final int limit) {
        return Collections.synchronizedMap(new LinkedHashMap<String, T>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, T> eldest) {
                return size() > limit;
            }
        });
    }
}

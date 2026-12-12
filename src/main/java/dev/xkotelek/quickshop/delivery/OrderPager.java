package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonObject;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class OrderPager {
    public static final int[] LIMITS = {50, 10, 1};

    public interface Fetcher {
        OrderPage fetch(String cursor, int limit) throws Exception;
    }

    public interface Reporter {
        void failed(String cursor, int limit, Exception error, boolean retrying);

        void recovered(String cursor);
    }

    public static final class Batch {
        public final List<JsonObject> orders;
        public final String resume;
        public final Exception failure;
        public final String failedAt;
        public final boolean legacy;
        public final boolean truncated;

        Batch(List<JsonObject> orders, String resume, Exception failure, boolean legacy, boolean truncated) {
            this(orders, resume, failure, null, legacy, truncated);
        }

        Batch(List<JsonObject> orders, String resume, Exception failure, String failedAt, boolean legacy, boolean truncated) {
            this.orders = Collections.unmodifiableList(orders);
            this.resume = resume;
            this.failure = failure;
            this.failedAt = failedAt;
            this.legacy = legacy;
            this.truncated = truncated;
        }
    }

    private OrderPager() {
    }

    public static List<JsonObject> collect(Fetcher fetcher, int maxPages) throws Exception {
        Batch batch = collect(fetcher, maxPages, null, null);
        if (batch.failure != null) throw batch.failure;
        return batch.orders;
    }

    public static Batch collect(Fetcher fetcher, int maxPages, String start, Reporter reporter) {
        List<JsonObject> orders = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        Set<String> seenCursors = new HashSet<>();
        String cursor = start;
        int level = 0;
        boolean legacy = false;
        boolean truncated = false;
        for (int page = 0; page < maxPages; page++) {
            OrderPage result = null;
            Exception failure = null;
            for (; level < LIMITS.length; level++) {
                try {
                    result = fetcher.fetch(cursor, LIMITS[level]);
                    break;
                } catch (Exception e) {
                    failure = e;
                    boolean retrying = level + 1 < LIMITS.length && smallerPageMayHelp(e);
                    if (reporter != null) reporter.failed(cursor, LIMITS[level], e, retrying);
                    if (!retrying) break;
                }
            }
            if (result == null) return new Batch(orders, null, failure, cursor, legacy, truncated);
            if (reporter != null && level == 0) reporter.recovered(cursor);
            legacy |= result.legacy();
            truncated |= result.truncated();
            for (JsonObject order : result.orders()) {
                String id = Json.string(order, "id", null);
                if (id != null && seenIds.add(id)) orders.add(order);
            }
            String next = result.nextCursor();
            if (next == null || result.orders().isEmpty() || !seenCursors.add(next)) return new Batch(orders, null, null, legacy, truncated);
            cursor = next;
        }
        return new Batch(orders, cursor, null, legacy, truncated);
    }

    static boolean smallerPageMayHelp(Exception e) {
        if (e instanceof OrderPage.ApiException) return ((OrderPage.ApiException) e).status >= 500;
        return e instanceof Http.TooLargeException || e instanceof OrderPage.UnreadableException || e instanceof SocketTimeoutException;
    }
}

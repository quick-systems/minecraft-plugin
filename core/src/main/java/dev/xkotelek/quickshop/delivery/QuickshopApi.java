package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonObject;

import java.util.function.Supplier;

// The quickshop plugin API, the same on every platform.
public final class QuickshopApi implements DeliveryEngine.Api {
    public static final String BASE_URL = "https://quickshop.kotelek.dev";
    public static final int MAX_ERROR_LENGTH = 300;

    private final String baseUrl;
    private volatile String shopId = "";
    private volatile String apiKey = "";
    private volatile String serverIp = "";
    private volatile Supplier<ServerStats> stats = () -> null;

    public QuickshopApi() {
        this(BASE_URL);
    }

    QuickshopApi(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public void configure(String shopId, String apiKey, String serverIp) {
        this.shopId = shopId == null ? "" : shopId;
        this.apiKey = apiKey == null ? "" : apiKey;
        this.serverIp = serverIp == null ? "" : serverIp.trim();
    }

    // Heartbeat figures for the poll. The supplier runs on the poll thread, so it must only return
    // values that are safe to read there, such as figures cached on the main thread.
    public void stats(Supplier<ServerStats> stats) {
        this.stats = stats == null ? () -> null : stats;
    }

    public boolean configured() {
        return !shopId.isEmpty() && !apiKey.isEmpty();
    }

    @Override
    public OrderPage fetch(String cursor) throws Exception {
        return fetch(cursor, OrderPager.LIMITS[0]);
    }

    @Override
    public OrderPage fetch(String cursor, int limit) throws Exception {
        String url = baseUrl + "/api/plugin/orders/undelivered?shop_id=" + Http.encode(shopId) + "&limit=" + limit;
        String ip = serverIp;
        if (!ip.isEmpty()) url += "&ip=" + Http.encode(ip);
        if (cursor != null) url += "&cursor=" + Http.encode(cursor);
        else url += statsQuery();
        Http.Response response = Http.api("GET", url, apiKey, null, true).throwIfRateLimited();
        if (response.truncated) return OrderPage.parseTruncated(response.status, response.body);
        return OrderPage.parse(response.status, response.body);
    }

    @Override
    public String shop() {
        return shopId;
    }

    @Override
    public ClaimResult claim(String orderId) throws Exception {
        return claim(orderId, null);
    }

    @Override
    public ClaimResult claim(String orderId, String claimToken) throws Exception {
        return claim(null, orderId, claimToken);
    }

    @Override
    public ClaimResult claim(String shop, String orderId, String claimToken) throws Exception {
        String body = ClaimResult.requestBody(shop == null || shop.isEmpty() ? shopId : shop, orderId, claimToken);
        Http.Response response = Http.api("POST", baseUrl + "/api/plugin/orders/complete", apiKey, body).throwIfRateLimited();
        return ClaimResult.parse(response.status, response.body);
    }

    // Sent once per poll with the first page. Never fails the poll: unreadable figures are left out.
    String statsQuery() {
        try {
            ServerStats current = stats.get();
            return current == null ? "" : current.query();
        } catch (RuntimeException e) {
            return "";
        }
    }

    @Override
    public int reportFailure(String shop, String orderId, String error) throws Exception {
        return reportFailure(shop, orderId, null, error);
    }

    @Override
    public int reportFailure(String shop, String orderId, String claimToken, String error) throws Exception {
        String body = failureBody(shop == null || shop.isEmpty() ? shopId : shop, orderId, claimToken, error, apiKey);
        return Http.api("POST", baseUrl + "/api/plugin/orders/fail", apiKey, body).status;
    }

    static String failureBody(String shopId, String orderId, String error, String apiKey) {
        return failureBody(shopId, orderId, null, error, apiKey);
    }

    // The claim token lets quickshop turn the claimed (delivered) order back into a failed one. Without it the
    // report only informs the seller about an order that is still waiting.
    static String failureBody(String shopId, String orderId, String claimToken, String error, String apiKey) {
        JsonObject payload = new JsonObject();
        payload.addProperty("shop_id", shopId);
        payload.addProperty("order_id", orderId);
        if (claimToken != null && !claimToken.isEmpty()) payload.addProperty("claim_token", claimToken);
        payload.addProperty("error", failureMessage(error, apiKey));
        return Json.toJson(payload);
    }

    // At most MAX_ERROR_LENGTH characters on one line, with the API key masked should it ever appear.
    static String failureMessage(String error, String apiKey) {
        String message = error == null || error.trim().isEmpty() ? "Command failed" : error;
        if (apiKey != null && !apiKey.isEmpty()) message = message.replace(apiKey, "***");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < message.length(); i++) {
            char c = message.charAt(i);
            out.append(Character.isISOControl(c) ? ' ' : c);
        }
        String clean = out.toString().trim();
        if (clean.length() > MAX_ERROR_LENGTH) clean = clean.substring(0, MAX_ERROR_LENGTH - 3) + "...";
        return clean;
    }

    public static Connection test(String shopId, String apiKey) {
        return test(BASE_URL, shopId, apiKey);
    }

    static Connection test(String baseUrl, String shopId, String apiKey) {
        String url = baseUrl + "/api/plugin/test?shop_id=" + Http.encode(shopId);
        try {
            Http.Response response = Http.api("GET", url, apiKey, null);
            JsonObject body = Json.parseObject(response.body);
            if (response.rateLimited()) {
                return new Connection(Connection.Status.RATE_LIMITED, Backoff.retryAfterMs(response.retryAfter, System.currentTimeMillis()), null);
            }
            if (response.ok() && body != null && Json.isFalse(body, "error")) return new Connection(Connection.Status.CONNECTED, 0, null);
            return new Connection(Connection.Status.REFUSED, 0, null);
        } catch (Exception e) {
            return new Connection(Connection.Status.ERROR, 0, e.getMessage());
        }
    }

    public static final class Connection {
        public enum Status { CONNECTED, RATE_LIMITED, REFUSED, ERROR }

        public final Status status;
        public final long waitMs;
        public final String error;

        Connection(Status status, long waitMs, String error) {
            this.status = status;
            this.waitMs = waitMs;
            this.error = error;
        }

        public String retryIn() {
            long seconds = Math.max(1, (waitMs + 999) / 1000);
            return waitMs < 0 ? "a minute." : seconds == 1 ? "1 second." : seconds + " seconds.";
        }
    }
}

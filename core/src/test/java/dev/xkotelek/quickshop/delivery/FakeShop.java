package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

final class FakeShop implements DeliveryEngine.Api {
    final Map<String, JsonObject> orders = new LinkedHashMap<>();
    final Map<String, Boolean> delivered = new LinkedHashMap<>();
    final AtomicInteger fetches = new AtomicInteger();
    final AtomicInteger claims = new AtomicInteger();
    final List<String> claimed = new ArrayList<>();
    final Map<String, String> tokens = new LinkedHashMap<>();
    final List<Integer> limits = new ArrayList<>();
    int pageSize = 50;
    final Set<String> refunded = new HashSet<>();
    final Set<String> disputed = new HashSet<>();
    boolean legacyComplete = false;
    final List<String> failures = new ArrayList<>();
    final List<String> failureTokens = new ArrayList<>();
    int failStatus = 200;
    boolean failThrows = false;

    static JsonObject order(String id, String nickname, String... commands) {
        JsonObject order = new JsonObject();
        order.addProperty("id", id);
        order.addProperty("product", "Rank");
        order.addProperty("nickname", nickname);
        order.addProperty("server", "");
        JsonArray actions = new JsonArray();
        for (String command : commands) {
            JsonObject action = new JsonObject();
            action.addProperty("type", "command");
            action.addProperty("command", command);
            actions.add(action);
        }
        order.add("actions", new JsonPrimitive(Json.toJson(actions)));
        return order;
    }

    synchronized FakeShop add(JsonObject order) {
        String id = order.get("id").getAsString();
        orders.put(id, order);
        delivered.put(id, false);
        return this;
    }

    // What "Retry delivery" does in quickshop: the order is undelivered again and no claim token is on it.
    synchronized void retry(String orderId) {
        delivered.put(orderId, false);
        tokens.remove(orderId);
    }

    @Override
    public synchronized OrderPage fetch(String cursor) {
        return fetch(cursor, pageSize);
    }

    @Override
    public synchronized OrderPage fetch(String cursor, int limit) {
        fetches.incrementAndGet();
        limits.add(limit);
        int size = Math.min(limit, pageSize);
        List<JsonObject> page = new ArrayList<>();
        boolean started = cursor == null;
        String last = null;
        for (Map.Entry<String, JsonObject> entry : orders.entrySet()) {
            if (delivered.get(entry.getKey()) || refunded.contains(entry.getKey()) || disputed.contains(entry.getKey())) continue;
            if (!started) {
                if (entry.getKey().equals(cursor)) started = true;
                continue;
            }
            if (page.size() == size) break;
            page.add(entry.getValue().deepCopy());
            last = entry.getKey();
        }
        return new OrderPage(page, page.size() == size ? last : null);
    }

    @Override
    public synchronized ClaimResult claim(String orderId) {
        return claim(orderId, null);
    }

    @Override
    public synchronized ClaimResult claim(String orderId, String claimToken) {
        claims.incrementAndGet();
        if (!delivered.containsKey(orderId)) return ClaimResult.parse(404, "{\"error\":true,\"message\":\"Order not found\"}");
        if (refunded.contains(orderId)) {
            return ClaimResult.parse(409, "{\"error\":true,\"refunded\":true,\"message\":\"Order was refunded\"}");
        }
        if (disputed.contains(orderId) && !legacyComplete) {
            if (delivered.get(orderId) && claimToken != null && claimToken.equals(tokens.get(orderId))) {
                delivered.put(orderId, false);
                tokens.remove(orderId);
            }
            return ClaimResult.parse(409, "{\"error\":true,\"disputed\":true,\"message\":\"Order is held while its payment is disputed\"}");
        }
        if (delivered.get(orderId)) {
            if (!legacyComplete && claimToken != null && claimToken.equals(tokens.get(orderId))) {
                return ClaimResult.parse(200, "{\"error\":false,\"claimed\":true,\"message\":\"order completed\"}");
            }
            if (legacyComplete) return ClaimResult.parse(200, "{\"error\":false,\"message\":\"order completed\"}");
            return ClaimResult.parse(409, "{\"error\":true,\"already_delivered\":true,\"message\":\"Order already delivered\"}");
        }
        delivered.put(orderId, true);
        claimed.add(orderId);
        if (claimToken != null) tokens.put(orderId, claimToken);
        if (legacyComplete) return ClaimResult.parse(200, "{\"error\":false,\"message\":\"order completed\"}");
        return ClaimResult.parse(200, "{\"error\":false,\"claimed\":true,\"message\":\"order completed\"}");
    }

    @Override
    public synchronized int reportFailure(String shopId, String orderId, String error) throws Exception {
        return reportFailure(shopId, orderId, null, error);
    }

    @Override
    public synchronized int reportFailure(String shopId, String orderId, String claimToken, String error) throws Exception {
        failures.add(orderId + "|" + error);
        failureTokens.add(claimToken);
        if (failThrows) throw new java.io.IOException("connection refused");
        return failStatus;
    }
}

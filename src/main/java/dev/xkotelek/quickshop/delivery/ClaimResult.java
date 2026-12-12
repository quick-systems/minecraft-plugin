package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonObject;

public final class ClaimResult {
    public enum Outcome { CLAIMED, ALREADY_DELIVERED, REFUSED }

    public static final String ORDER_NOT_FOUND = "Order not found";

    private final Outcome outcome;
    private final String message;
    private final boolean settled;
    private final boolean legacy;

    private ClaimResult(Outcome outcome, String message, boolean settled, boolean legacy) {
        this.outcome = outcome;
        this.message = message;
        this.settled = settled;
        this.legacy = legacy;
    }

    public Outcome outcome() {
        return outcome;
    }

    public String message() {
        return message;
    }

    public boolean claimed() {
        return outcome == Outcome.CLAIMED;
    }

    public boolean settled() {
        return settled;
    }

    public boolean legacy() {
        return legacy;
    }

    public static ClaimResult parse(int status, String body) {
        JsonObject json = Json.parseObject(body);
        String message = json == null ? "HTTP " + status : Json.string(json, "message", "HTTP " + status);
        if (json == null) return new ClaimResult(Outcome.REFUSED, message, false, false);
        if (status >= 200 && status < 300) {
            if (!Json.isFalse(json, "error")) return new ClaimResult(Outcome.REFUSED, message, false, false);
            if (Json.isTrue(json, "claimed")) return new ClaimResult(Outcome.CLAIMED, message, true, false);
            // quickshop builds before claim tokens confirm without a "claimed" field.
            if (!json.has("claimed")) return new ClaimResult(Outcome.CLAIMED, message, true, true);
            return new ClaimResult(Outcome.REFUSED, message, false, false);
        }
        boolean settled = status == 409 || (status == 404 && ORDER_NOT_FOUND.equals(Json.string(json, "message", null)));
        if (Json.isTrue(json, "already_delivered")) return new ClaimResult(Outcome.ALREADY_DELIVERED, message, settled, false);
        return new ClaimResult(Outcome.REFUSED, message, settled, false);
    }

    public static String requestBody(String shopId, String orderId) {
        return requestBody(shopId, orderId, null);
    }

    public static String requestBody(String shopId, String orderId, String claimToken) {
        JsonObject payload = new JsonObject();
        payload.addProperty("shop_id", shopId);
        payload.addProperty("order_id", orderId);
        if (claimToken != null) payload.addProperty("claim_token", claimToken);
        return Json.toJson(payload);
    }
}

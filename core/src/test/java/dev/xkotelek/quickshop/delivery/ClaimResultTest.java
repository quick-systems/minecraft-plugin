package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClaimResultTest {
    @Test
    void onlyAnExplicitClaimFromA2xxResponseCountsAsOwnership() {
        assertTrue(ClaimResult.parse(200, "{\"error\":false,\"claimed\":true,\"message\":\"order completed\"}").claimed());
    }

    @Test
    void aRateLimitedClaimIsNeitherClaimedNorSettled() {
        ClaimResult result = ClaimResult.parse(429, "{\"error\":true,\"message\":\"Too many requests - slow down and try again shortly.\"}");
        assertFalse(result.claimed());
        assertFalse(result.settled());
        assertFalse(ClaimResult.parse(429, "").settled());
    }

    @Test
    void anAlreadyDeliveredOrderIsNeverClaimed() {
        ClaimResult result = ClaimResult.parse(409, "{\"error\":true,\"already_delivered\":true,\"message\":\"Order already delivered\"}");
        assertFalse(result.claimed());
        assertEquals(ClaimResult.Outcome.ALREADY_DELIVERED, result.outcome());
        assertEquals("Order already delivered", result.message());
    }

    @Test
    void lookalikeBodiesAreRefused() {
        String[][] cases = {
                {"200", "{\"error\":false,\"claimed\":\"true\"}"},
                {"200", "{\"claimed\":true}"},
                {"200", "{\"error\":\"false\",\"claimed\":true}"},
                {"200", "{\"error\":true,\"claimed\":true}"},
                {"500", "{\"error\":false,\"claimed\":true}"},
                {"302", "{\"error\":false,\"claimed\":true}"},
                {"200", "<html>\"error\":false,\"claimed\":true</html>"},
                {"200", "[{\"error\":false,\"claimed\":true}]"},
                {"200", ""},
                {"200", null},
                {"409", "{\"error\":true,\"message\":\"Order was refunded\"}"},
        };
        for (String[] c : cases) {
            ClaimResult result = ClaimResult.parse(Integer.parseInt(c[0]), c[1]);
            assertFalse(result.claimed(), c[0] + " " + c[1]);
            assertEquals(ClaimResult.Outcome.REFUSED, result.outcome(), c[0] + " " + c[1]);
        }
    }

    @Test
    void onlyADefiniteAnswerFromQuickshopSettlesAClaim() {
        String[][] unsettled = {
                {"500", "{\"error\":false,\"claimed\":true}"},
                {"502", "{\"error\":true,\"message\":\"Bad gateway\"}"},
                {"504", "<html>Gateway Timeout</html>"},
                {"429", "{\"error\":true,\"message\":\"Too many requests\"}"},
                {"200", "<html>\"error\":false,\"claimed\":true</html>"},
                {"200", "[{\"error\":false,\"claimed\":true}]"},
                {"200", ""},
                {"200", null},
                {"302", "{\"error\":false,\"claimed\":true}"},
        };
        for (String[] c : unsettled) {
            ClaimResult result = ClaimResult.parse(Integer.parseInt(c[0]), c[1]);
            assertFalse(result.settled(), c[0] + " " + c[1]);
            assertFalse(result.claimed(), c[0] + " " + c[1]);
        }
        String[][] settled = {
                {"200", "{\"error\":false,\"claimed\":true}"},
                {"200", "{\"error\":false,\"message\":\"order completed\"}"},
                {"409", "{\"error\":true,\"already_delivered\":true}"},
                {"409", "{\"error\":true,\"message\":\"Order was refunded\"}"},
                {"409", "{\"error\":true,\"oversized\":true}"},
                {"404", "{\"error\":true,\"message\":\"Order not found\"}"},
        };
        for (String[] c : settled) assertTrue(ClaimResult.parse(Integer.parseInt(c[0]), c[1]).settled(), c[0] + " " + c[1]);
    }

    @Test
    void theSuccessBodyOfTheDeployedQuickshopWithoutClaimedCountsAsAClaim() {
        ClaimResult legacy = ClaimResult.parse(200, "{\"error\":false,\"message\":\"order completed\"}");
        assertTrue(legacy.claimed());
        assertTrue(legacy.settled());
        assertTrue(legacy.legacy());
        ClaimResult current = ClaimResult.parse(200, "{\"error\":false,\"claimed\":true,\"message\":\"order completed\"}");
        assertTrue(current.claimed());
        assertFalse(current.legacy());
        ClaimResult declined = ClaimResult.parse(200, "{\"error\":false,\"claimed\":false}");
        assertFalse(declined.claimed());
        assertFalse(declined.settled());
    }

    @Test
    void authAndConfigErrorsNeverSettleAClaim() {
        String[][] unsettled = {
                {"401", "{\"error\":true,\"message\":\"Invalid API key\"}"},
                {"401", "{\"error\":true,\"message\":\"Missing API key\"}"},
                {"400", "{\"error\":true,\"message\":\"Missing shop_id\"}"},
                {"400", "{\"error\":true,\"message\":\"Missing order_id\"}"},
                {"404", "{\"error\":true,\"message\":\"No shop with that id for this key\"}"},
                {"404", "{\"error\":true}"},
                {"403", "{\"error\":true,\"message\":\"Forbidden\"}"},
                {"410", "{\"error\":true,\"message\":\"Gone\"}"},
                {"200", "{\"error\":true,\"message\":\"order completed\"}"},
        };
        for (String[] c : unsettled) {
            ClaimResult result = ClaimResult.parse(Integer.parseInt(c[0]), c[1]);
            assertFalse(result.settled(), c[0] + " " + c[1]);
            assertFalse(result.claimed(), c[0] + " " + c[1]);
        }
        assertTrue(ClaimResult.parse(409, "{\"error\":true,\"disputed\":true}").settled());
        assertTrue(ClaimResult.parse(404, "{\"error\":true,\"message\":\"" + ClaimResult.ORDER_NOT_FOUND + "\"}").settled());
    }

    @Test
    void theClaimTokenIsSentOnlyWhenThereIsOne() {
        JsonObject parsed = Json.parseObject(ClaimResult.requestBody("shop_1", "order_1", "0b7f6c1e-3c1a-4d55-9f8e-0d5f1e0a2b3c"));
        assertEquals(3, parsed.size());
        assertEquals("0b7f6c1e-3c1a-4d55-9f8e-0d5f1e0a2b3c", parsed.get("claim_token").getAsString());
        assertEquals(2, Json.parseObject(ClaimResult.requestBody("shop_1", "order_1", null)).size());
    }

    @Test
    void theRequestBodyIsBuiltWithGsonSoQuotesCannotAddFields() {
        String body = ClaimResult.requestBody("shop\",\"order_id\":\"other", "order_1");
        JsonObject parsed = Json.parseObject(body);
        assertEquals(2, parsed.size());
        assertEquals("shop\",\"order_id\":\"other", parsed.get("shop_id").getAsString());
        assertEquals("order_1", parsed.get("order_id").getAsString());
    }
}

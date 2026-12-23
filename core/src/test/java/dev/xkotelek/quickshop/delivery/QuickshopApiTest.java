package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuickshopApiTest {
    private HttpServer server;
    private String base;
    private final List<String> requests = Collections.synchronizedList(new ArrayList<String>());
    private volatile int status = 200;
    private volatile String answer = "{\"error\":false,\"orders\":[],\"next_cursor\":null}";
    private volatile String retryAfter;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
        base = "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body;
        try (InputStream in = exchange.getRequestBody()) {
            body = new String(Http.readCapped(in, 4096), StandardCharsets.UTF_8);
        }
        requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " key=" + exchange.getRequestHeaders().getFirst("x-api-key")
                + (body.isEmpty() ? "" : " " + body));
        if (retryAfter != null) exchange.getResponseHeaders().add("Retry-After", retryAfter);
        byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Test
    void anUnconfiguredApiSaysSo() {
        QuickshopApi api = new QuickshopApi(base);
        assertFalse(api.configured());
        api.configure("shop_1", "", "");
        assertFalse(api.configured());
        api.configure("shop_1", "key", null);
        assertTrue(api.configured());
    }

    @Test
    void fetchSendsTheShopTheServerAndTheCursor() throws Exception {
        QuickshopApi api = new QuickshopApi(base);
        api.configure("shop 1", "secret", " 10.0.0.5:25565 ");
        api.fetch(null);
        api.fetch("c/2", 10);
        assertEquals("GET /api/plugin/orders/undelivered?shop_id=shop+1&limit=50&ip=10.0.0.5%3A25565 key=secret", requests.get(0));
        assertEquals("GET /api/plugin/orders/undelivered?shop_id=shop+1&limit=10&ip=10.0.0.5%3A25565&cursor=c%2F2 key=secret", requests.get(1));
    }

    @Test
    void aSingleServerSendsNoAddress() throws Exception {
        QuickshopApi api = new QuickshopApi(base);
        api.configure("shop_1", "secret", "");
        api.fetch(null);
        assertEquals("GET /api/plugin/orders/undelivered?shop_id=shop_1&limit=50 key=secret", requests.get(0));
    }

    @Test
    void aClaimGoesToTheShopItWasSentFor() throws Exception {
        QuickshopApi api = new QuickshopApi(base);
        api.configure("shop_new", "secret", "");
        answer = "{\"error\":false,\"claimed\":true}";
        assertTrue(api.claim("shop_old", "order_1", "token").claimed());
        api.claim("order_2", "token2");
        JsonObject first = Json.parseObject(requests.get(0).substring(requests.get(0).indexOf('{')));
        JsonObject second = Json.parseObject(requests.get(1).substring(requests.get(1).indexOf('{')));
        assertTrue(requests.get(0).startsWith("POST /api/plugin/orders/complete key=secret"));
        assertEquals("shop_old", Json.string(first, "shop_id", null));
        assertEquals("token", Json.string(first, "claim_token", null));
        assertEquals("shop_new", Json.string(second, "shop_id", null));
        assertEquals("order_2", Json.string(second, "order_id", null));
    }

    @Test
    void theConnectionTestReportsEachOutcome() {
        answer = "{\"error\":false}";
        assertEquals(QuickshopApi.Connection.Status.CONNECTED, QuickshopApi.test(base, "shop_1", "secret").status);
        assertEquals("GET /api/plugin/test?shop_id=shop_1 key=secret", requests.get(0));

        status = 401;
        answer = "{\"error\":true,\"message\":\"Invalid API key\"}";
        assertEquals(QuickshopApi.Connection.Status.REFUSED, QuickshopApi.test(base, "shop_1", "secret").status);

        status = 429;
        retryAfter = "7";
        QuickshopApi.Connection limited = QuickshopApi.test(base, "shop_1", "secret");
        assertEquals(QuickshopApi.Connection.Status.RATE_LIMITED, limited.status);
        assertEquals("7 seconds.", limited.retryIn());

        retryAfter = null;
        assertEquals("a minute.", QuickshopApi.test(base, "shop_1", "secret").retryIn());

        assertEquals(QuickshopApi.Connection.Status.ERROR, QuickshopApi.test("http://127.0.0.1:1", "shop_1", "secret").status);
    }

    @Test
    void theFirstPageCarriesTheServerStatsAndLaterPagesDoNot() throws Exception {
        QuickshopApi api = new QuickshopApi(base);
        api.configure("shop_1", "secret", "");
        api.stats(() -> new ServerStats(5, 20, "Paper 1.21.4", "1.9.2"));
        api.fetch(null);
        api.fetch("c2", 10);
        assertEquals("GET /api/plugin/orders/undelivered?shop_id=shop_1&limit=50&players=5&max_players=20&platform=Paper+1.21.4&version=1.9.2 key=secret", requests.get(0));
        assertEquals("GET /api/plugin/orders/undelivered?shop_id=shop_1&limit=10&cursor=c2 key=secret", requests.get(1));
    }

    @Test
    void statsThatCannotBeReadNeverFailThePoll() throws Exception {
        QuickshopApi api = new QuickshopApi(base);
        api.configure("shop_1", "secret", "");
        api.stats(() -> {
            throw new IllegalStateException("not on the main thread");
        });
        api.fetch(null);
        api.stats(() -> null);
        api.fetch(null);
        api.stats(() -> new ServerStats(null, null, "Velocity 3.4.0", null));
        api.fetch(null);
        assertEquals("GET /api/plugin/orders/undelivered?shop_id=shop_1&limit=50 key=secret", requests.get(0));
        assertEquals("GET /api/plugin/orders/undelivered?shop_id=shop_1&limit=50 key=secret", requests.get(1));
        assertEquals("GET /api/plugin/orders/undelivered?shop_id=shop_1&limit=50&platform=Velocity+3.4.0 key=secret", requests.get(2));
    }

    @Test
    void aFailureReportPostsTheShopTheOrderAndTheError() throws Exception {
        QuickshopApi api = new QuickshopApi(base);
        api.configure("shop_new", "secret", "");
        answer = "{\"recorded\":true}";
        assertEquals(200, api.reportFailure("shop_old", "order_1~2", "Command 1/2 failed or is unknown: give Steve diamond"));
        assertEquals(200, api.reportFailure(null, "order_2", "boom"));
        assertTrue(requests.get(0).startsWith("POST /api/plugin/orders/fail key=secret {"));
        JsonObject first = Json.parseObject(requests.get(0).substring(requests.get(0).indexOf('{')));
        JsonObject second = Json.parseObject(requests.get(1).substring(requests.get(1).indexOf('{')));
        assertEquals(3, first.size());
        assertEquals("shop_old", Json.string(first, "shop_id", null));
        assertEquals("order_1~2", Json.string(first, "order_id", null));
        assertEquals("Command 1/2 failed or is unknown: give Steve diamond", Json.string(first, "error", null));
        assertEquals("shop_new", Json.string(second, "shop_id", null));
    }

    @Test
    void aFailureReportAnswersWithTheStatusInsteadOfThrowing() throws Exception {
        QuickshopApi api = new QuickshopApi(base);
        api.configure("shop_1", "secret", "");
        status = 404;
        answer = "{\"error\":true}";
        assertEquals(404, api.reportFailure(null, "order_1", "boom"));
        status = 409;
        answer = "{\"error\":true,\"already_delivered\":true}";
        assertEquals(409, api.reportFailure(null, "order_1", "boom"));
        status = 429;
        retryAfter = "30";
        assertEquals(429, api.reportFailure(null, "order_1", "boom"));
    }

    @Test
    void aFailureReportCarriesTheClaimTokenWhenThereIsOne() throws Exception {
        QuickshopApi api = new QuickshopApi(base);
        api.configure("shop_1", "secret", "");
        answer = "{\"recorded\":true}";
        assertEquals(200, api.reportFailure(null, "order_1~2", "tok-1234567890abcdef", "Command 1/1 failed with \"Invalid integer '2.00'\": give Steve diamond 2.00"));
        JsonObject body = Json.parseObject(requests.get(0).substring(requests.get(0).indexOf('{')));
        assertEquals(4, body.size());
        assertEquals("order_1~2", Json.string(body, "order_id", null));
        assertEquals("tok-1234567890abcdef", Json.string(body, "claim_token", null));
        assertEquals(3, Json.parseObject(QuickshopApi.failureBody("shop_1", "order_1", null, "boom", "secret")).size(), "no token, no claim_token field");
    }

    @Test
    void theErrorIsShortOneLineAndNeverHoldsTheKey() {
        String body = QuickshopApi.failureBody("shop_1", "order_1", "eco give Steve 10 secret-key\nsecond line", "secret-key");
        JsonObject parsed = Json.parseObject(body);
        assertEquals("eco give Steve 10 *** second line", Json.string(parsed, "error", null));
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 1000; i++) huge.append('x');
        String message = QuickshopApi.failureMessage(huge.toString(), "");
        assertEquals(QuickshopApi.MAX_ERROR_LENGTH, message.length());
        assertTrue(message.endsWith("..."));
        assertEquals("Command failed", QuickshopApi.failureMessage(" ", "key"));
    }
}

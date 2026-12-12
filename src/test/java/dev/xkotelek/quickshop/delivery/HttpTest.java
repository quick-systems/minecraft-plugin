package dev.xkotelek.quickshop.delivery;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpTest {
    private HttpServer server;
    private String base;
    private final AtomicReference<String> redirectedKey = new AtomicReference<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", base + "/target");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/target", exchange -> {
            redirectedKey.set(exchange.getRequestHeaders().getFirst("x-api-key"));
            byte[] body = "{\"error\":false}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/huge-error", exchange -> {
            exchange.sendResponseHeaders(500, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                byte[] chunk = new byte[64 * 1024];
                for (int i = 0; i < 40; i++) out.write(chunk);
            } catch (IOException ignored) {
            }
        });
        server.createContext("/huge-list", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write("{\"error\":false,\"orders\":[".getBytes(StandardCharsets.UTF_8));
                byte[] chunk = new byte[64 * 1024];
                java.util.Arrays.fill(chunk, (byte) 'x');
                for (int i = 0; i < 40; i++) out.write(chunk);
            } catch (IOException ignored) {
            }
        });
        server.createContext("/limited", exchange -> {
            byte[] body = "{\"error\":true,\"message\":\"Too many requests - slow down and try again shortly.\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Retry-After", "42");
            exchange.sendResponseHeaders(429, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/limited-huge", exchange -> {
            exchange.getResponseHeaders().add("retry-after", "Sun, 06 Nov 1994 08:49:37 GMT");
            exchange.sendResponseHeaders(429, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                byte[] chunk = new byte[64 * 1024];
                for (int i = 0; i < 40; i++) out.write(chunk);
            } catch (IOException ignored) {
            }
        });
        server.createContext("/echo", exchange -> {
            byte[] body = Http.readCapped(exchange.getRequestBody(), 4096);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void theApiKeyIsNeverSentToARedirectTarget() {
        assertThrows(IOException.class, () -> Http.api("GET", base + "/redirect", "secret-key", null));
        assertNull(redirectedKey.get());
    }

    @Test
    void anOversizedErrorBodyIsCutOff() {
        IOException e = assertThrows(IOException.class, () -> Http.api("GET", base + "/huge-error", "k", null));
        assertEquals("response is larger than " + Http.MAX_BODY_BYTES + " bytes", e.getMessage());
    }

    @Test
    void theRequestBodyIsSentAsIs() throws IOException {
        Http.Response response = Http.api("POST", base + "/echo", "k", "{\"shop_id\":\"a\\\"b\",\"order_id\":\"o\"}");
        assertEquals(200, response.status);
        assertEquals("{\"shop_id\":\"a\\\"b\",\"order_id\":\"o\"}", response.body);
    }

    @Test
    void a429CarriesItsRetryAfterHeaderAndThrowsWhenAsked() throws IOException {
        Http.Response response = Http.api("GET", base + "/limited", "k", null);
        assertEquals(429, response.status);
        assertTrue(response.rateLimited());
        assertEquals("42", response.retryAfter);
        Http.RateLimitedException e = assertThrows(Http.RateLimitedException.class, response::throwIfRateLimited);
        assertEquals("42", e.retryAfter);

        Http.Response list = Http.api("GET", base + "/limited", "k", null, true);
        assertThrows(Http.RateLimitedException.class, list::throwIfRateLimited);
        Http.Response fine = Http.api("GET", base + "/target", "k", null);
        assertFalse(fine.rateLimited());
        assertNull(fine.retryAfter);
        assertEquals(fine, fine.throwIfRateLimited());
    }

    @Test
    void a429WithAnOversizedBodyIsStillReportedAsRateLimited() throws IOException {
        Http.Response response = Http.api("POST", base + "/limited-huge", "k", "{}");
        assertTrue(response.rateLimited());
        assertEquals("Sun, 06 Nov 1994 08:49:37 GMT", response.retryAfter);
    }

    @Test
    void readCappedAllowsExactlyTheLimit() throws IOException {
        assertEquals(4, Http.readCapped(new ByteArrayInputStream(new byte[4]), 4).length);
        assertThrows(IOException.class, () -> Http.readCapped(new ByteArrayInputStream(new byte[5]), 4));
    }

    @Test
    void anOrderListLargerThanTheCapIsReadUpToTheCapWhenAPrefixIsAllowed() throws IOException {
        Http.Response response = Http.api("GET", base + "/huge-list", "k", null, true);
        assertEquals(200, response.status);
        assertTrue(response.truncated);
        assertEquals(Http.MAX_BODY_BYTES, response.body.length());
        assertThrows(Http.TooLargeException.class, () -> Http.api("GET", base + "/huge-list", "k", null));
        assertFalse(Http.api("GET", base + "/target", "k", null, true).truncated);
    }

    @Test
    void readPrefixStopsExactlyAtTheLimit() throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        assertFalse(Http.readPrefix(new ByteArrayInputStream(new byte[4]), 4, out));
        assertEquals(4, out.size());
        out.reset();
        assertTrue(Http.readPrefix(new ByteArrayInputStream(new byte[5]), 4, out));
        assertEquals(4, out.size());
    }
}

package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderPagerTest {
    @Test
    void pagesThroughEveryPageUntilTheCursorEnds() throws Exception {
        FakeShop shop = new FakeShop();
        for (int i = 0; i < 123; i++) shop.add(FakeShop.order(String.format("order_%03d", i), "Steve"));
        List<JsonObject> all = OrderPager.collect(shop::fetch, 10);
        assertEquals(123, all.size());
        assertEquals("order_122", all.get(122).get("id").getAsString());
        assertEquals(3, shop.fetches.get());
    }

    @Test
    void stopsAtTheHardPageCap() throws Exception {
        FakeShop shop = new FakeShop();
        shop.pageSize = 2;
        for (int i = 0; i < 100; i++) shop.add(FakeShop.order("order_" + i, "Steve"));
        assertEquals(20, OrderPager.collect(shop::fetch, 10).size());
        assertEquals(10, shop.fetches.get());
    }

    @Test
    void aBatchResumesWhereThePageCapStoppedAndRestartsAfterTheEnd() {
        FakeShop shop = new FakeShop();
        shop.pageSize = 2;
        for (int i = 0; i < 5; i++) shop.add(FakeShop.order("order_" + i, "Steve"));
        OrderPager.Batch first = OrderPager.collect(shop::fetch, 2, null, null);
        assertEquals(4, first.orders.size());
        assertEquals("order_3", first.resume);
        OrderPager.Batch second = OrderPager.collect(shop::fetch, 2, first.resume, null);
        assertEquals(1, second.orders.size());
        assertEquals("order_4", second.orders.get(0).get("id").getAsString());
        assertNull(second.resume);
        assertNull(second.failure);
    }

    @Test
    void onlyReadFailuresFallBackToSmallerPages() {
        assertTrue(OrderPager.smallerPageMayHelp(new Http.TooLargeException(10)));
        assertTrue(OrderPager.smallerPageMayHelp(new OrderPage.UnreadableException("HTTP 200 with no JSON body")));
        assertTrue(OrderPager.smallerPageMayHelp(new OrderPage.ApiException(502, "bad gateway")));
        assertTrue(OrderPager.smallerPageMayHelp(new java.net.SocketTimeoutException("Read timed out")));
        assertFalse(OrderPager.smallerPageMayHelp(new OrderPage.ApiException(401, "Invalid API key")));
        assertFalse(OrderPager.smallerPageMayHelp(new OrderPage.ApiException(429, "Too many requests")));
        assertFalse(OrderPager.smallerPageMayHelp(new java.net.ConnectException("Connection refused")));
    }

    @Test
    void aRepeatedCursorOrDuplicateIdsCannotLoop() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        JsonObject order = FakeShop.order("order_1", "Steve");
        List<JsonObject> orders = new ArrayList<>(Collections.singletonList(order));
        List<JsonObject> out = OrderPager.collect((cursor, limit) -> {
            calls.incrementAndGet();
            return new OrderPage(orders, "same");
        }, 10);
        assertEquals(1, out.size());
        assertEquals(2, calls.get());
    }

    private static String listBody(boolean withCursor, int orders, int padding) {
        StringBuilder out = new StringBuilder("{\"error\":false,");
        if (withCursor) out.append("\"next_cursor\":null,");
        out.append("\"orders\":[");
        for (int i = 0; i < orders; i++) {
            if (i > 0) out.append(',');
            out.append("{\"id\":\"order_").append(i).append("\",\"nickname\":\"Steve\",\"actions\":\"");
            for (int j = 0; j < padding; j++) out.append('x');
            out.append("\"}");
        }
        return out.append("]}").toString();
    }

    @Test
    void aListWithoutTheCursorKeyIsMarkedAsTheDeployedQuickshop() throws Exception {
        assertTrue(OrderPage.parse(200, listBody(false, 2, 1)).legacy());
        assertFalse(OrderPage.parse(200, listBody(true, 2, 1)).legacy());
        assertFalse(OrderPage.parse(200, listBody(true, 2, 1)).truncated());
    }

    @Test
    void aCutOffDeployedListKeepsOnlyTheOrdersThatAreComplete() throws Exception {
        String body = listBody(false, 4, 400000);
        assertTrue(body.length() > Http.MAX_BODY_BYTES);
        OrderPage page = OrderPage.parseTruncated(200, body.substring(0, Http.MAX_BODY_BYTES));
        assertEquals(2, page.orders().size());
        assertEquals("order_1", page.orders().get(1).get("id").getAsString());
        assertTrue(page.legacy());
        assertTrue(page.truncated());
        assertNull(page.nextCursor());
        assertEquals(0, OrderPage.parseTruncated(200, listBody(false, 1, Http.MAX_BODY_BYTES).substring(0, Http.MAX_BODY_BYTES)).orders().size());
    }

    @Test
    void aCutOffListFromTheCurrentQuickshopOrAnErrorStillFallsBackToSmallerPages() {
        String cut = listBody(true, 4, 400000).substring(0, Http.MAX_BODY_BYTES);
        assertThrows(Http.TooLargeException.class, () -> OrderPage.parseTruncated(200, cut));
        assertThrows(Http.TooLargeException.class, () -> OrderPage.parseTruncated(500, listBody(false, 4, 400000).substring(0, Http.MAX_BODY_BYTES)));
        assertThrows(Http.TooLargeException.class, () -> OrderPage.parseTruncated(200, "{\"error\":true,\"orders\":[{\"id\":\"order_1\"}"));
        assertThrows(Http.TooLargeException.class, () -> OrderPage.parseTruncated(200, "<html>" + listBody(false, 1, 10)));
        FakeShop shop = new FakeShop().add(FakeShop.order("order_1", "Steve"));
        List<Integer> limits = new ArrayList<>();
        OrderPager.Batch batch = OrderPager.collect((cursor, limit) -> {
            limits.add(limit);
            if (limit > 1) return OrderPage.parseTruncated(200, cut);
            return shop.fetch(cursor, limit);
        }, 1, null, null);
        assertEquals(java.util.Arrays.asList(50, 10, 1), limits);
        assertEquals(1, batch.orders.size());
        assertFalse(batch.truncated);
    }
}

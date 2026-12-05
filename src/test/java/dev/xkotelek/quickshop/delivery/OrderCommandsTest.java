package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OrderCommandsTest {
    private static JsonElement actions(String json) {
        return new JsonPrimitive(json);
    }

    @Test
    void everyCommandActionRunsInOrderLikeTheServerWritesThem() throws Exception {
        JsonObject order = FakeShop.order("order_1", "Steve_1",
                "give {player} diamond 64", "give {player} diamond 64", "give {player} diamond 64", "lp user {player} parent add vip");
        assertEquals(Arrays.asList(
                "give Steve_1 diamond 64", "give Steve_1 diamond 64", "give Steve_1 diamond 64", "lp user Steve_1 parent add vip"),
                OrderCommands.extract(order.get("actions"), "Steve_1"));
    }

    @Test
    void everyPlaceholderSpellingIsReplaced() throws Exception {
        String raw = "[{\"type\":\"command\",\"command\":\"a {{player}} {player} %player%\"}]";
        assertEquals(Collections.singletonList("a Alex Alex Alex"), OrderCommands.extract(actions(raw), "Alex"));
    }

    @Test
    void nonCommandAndMalformedEntriesAreSkippedWithoutDroppingTheRest() throws Exception {
        String raw = "[{\"type\":\"message\",\"command\":\"no\"},3,{\"type\":\"COMMAND\",\"command\":\"one {player}\"},{\"type\":\"command\"},{\"type\":\"command\",\"command\":7},{\"type\":\"command\",\"command\":\"  \"},{\"type\":\"command\",\"command\":\"two\"}]";
        assertEquals(Arrays.asList("one Alex", "two"), OrderCommands.extract(actions(raw), "Alex"));
    }

    @Test
    void ordersWithoutActionsHaveNoCommands() throws Exception {
        assertEquals(Collections.emptyList(), OrderCommands.extract(null, "Alex"));
        assertEquals(Collections.emptyList(), OrderCommands.extract(JsonNull.INSTANCE, "Alex"));
        assertEquals(Collections.emptyList(), OrderCommands.extract(actions(""), "Alex"));
        assertEquals(Collections.emptyList(), OrderCommands.extract(actions("[]"), "Alex"));
    }

    @Test
    void unreadableActionsAreRefusedInsteadOfAbortingTheBatch() {
        assertThrows(OrderCommands.InvalidOrderException.class, () -> OrderCommands.extract(new JsonArray(), "Alex"));
        assertThrows(OrderCommands.InvalidOrderException.class, () -> OrderCommands.extract(new JsonPrimitive(5), "Alex"));
        assertThrows(OrderCommands.InvalidOrderException.class, () -> OrderCommands.extract(actions("{not json"), "Alex"));
        assertThrows(OrderCommands.InvalidOrderException.class, () -> OrderCommands.extract(actions("{\"type\":\"command\"}"), "Alex"));
    }

    @Test
    void anInvalidNicknameNeverProducesACommand() {
        JsonObject order = FakeShop.order("order_1", "x", "op {player}");
        for (String nickname : new String[]{"", "unknown player", "@a", "x 64", null}) {
            assertThrows(OrderCommands.InvalidOrderException.class, () -> OrderCommands.extract(order.get("actions"), nickname));
        }
    }
}

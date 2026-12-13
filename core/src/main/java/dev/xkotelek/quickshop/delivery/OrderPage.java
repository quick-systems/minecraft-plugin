package dev.xkotelek.quickshop.delivery;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class OrderPage {
    public static final class ApiException extends IOException {
        public final int status;

        public ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    public static final class UnreadableException extends IOException {
        public UnreadableException(String message) {
            super(message);
        }
    }

    private static final TypeAdapter<JsonElement> ELEMENTS = new Gson().getAdapter(JsonElement.class);

    private final List<JsonObject> orders;
    private final String nextCursor;
    private final boolean legacy;
    private final boolean truncated;

    public OrderPage(List<JsonObject> orders, String nextCursor) {
        this(orders, nextCursor, false, false);
    }

    public OrderPage(List<JsonObject> orders, String nextCursor, boolean legacy, boolean truncated) {
        this.orders = Collections.unmodifiableList(new ArrayList<>(orders));
        this.nextCursor = nextCursor == null || nextCursor.isEmpty() ? null : nextCursor;
        this.legacy = legacy;
        this.truncated = truncated;
    }

    public boolean legacy() {
        return legacy;
    }

    public boolean truncated() {
        return truncated;
    }

    public List<JsonObject> orders() {
        return orders;
    }

    public String nextCursor() {
        return nextCursor;
    }

    public static OrderPage parse(int status, String body) throws IOException {
        JsonObject json = Json.parseObject(body);
        if (json == null) {
            if (status >= 200 && status < 300) throw new UnreadableException("HTTP " + status + " with no JSON body");
            throw new ApiException(status, "HTTP " + status + " with no JSON body");
        }
        if (status < 200 || status >= 300 || !Json.isFalse(json, "error")) {
            throw new ApiException(status, "API error (HTTP " + status + "): " + Json.string(json, "message", "unknown"));
        }
        List<JsonObject> orders = new ArrayList<>();
        JsonElement list = json.get("orders");
        if (list != null && list.isJsonArray()) {
            JsonArray array = list.getAsJsonArray();
            for (JsonElement element : array) {
                if (element.isJsonObject()) orders.add(element.getAsJsonObject());
            }
        }
        // quickshop builds without paging send no next_cursor at all.
        return new OrderPage(orders, Json.string(json, "next_cursor", null), !json.has("next_cursor"), false);
    }

    // Streams the orders of a list cut off at the body cap and keeps the complete ones.
    public static OrderPage parseTruncated(int status, String body) throws IOException {
        if (status < 200 || status >= 300) throw new Http.TooLargeException(Http.MAX_BODY_BYTES);
        List<JsonObject> orders = new ArrayList<>();
        Boolean error = null;
        boolean listed = false;
        try (JsonReader reader = new JsonReader(new StringReader(body))) {
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if ("next_cursor".equals(name)) throw new Http.TooLargeException(Http.MAX_BODY_BYTES);
                if ("error".equals(name) && reader.peek() == JsonToken.BOOLEAN) {
                    error = reader.nextBoolean();
                } else if ("orders".equals(name) && Boolean.FALSE.equals(error)) {
                    listed = true;
                    reader.beginArray();
                    while (reader.hasNext()) {
                        JsonElement element = ELEMENTS.read(reader);
                        if (element.isJsonObject()) orders.add(element.getAsJsonObject());
                    }
                    break;
                } else if ("orders".equals(name)) {
                    break;
                } else {
                    reader.skipValue();
                }
            }
        } catch (Http.TooLargeException e) {
            throw e;
        } catch (IOException | RuntimeException ignored) {
        }
        if (!listed) throw new Http.TooLargeException(Http.MAX_BODY_BYTES);
        return new OrderPage(orders, null, true, true);
    }
}

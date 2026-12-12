package dev.xkotelek.quickshop.delivery;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

public final class Json {
    private static final Gson GSON = new Gson();

    private Json() {
    }

    public static JsonObject parseObject(String body) {
        if (body == null || body.isEmpty()) return null;
        try {
            // JsonParser.parseString needs Gson 2.8.6; Spigot 1.8.8 bundles 2.2.4.
            JsonElement parsed = GSON.fromJson(body, JsonElement.class);
            return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static String string(JsonObject object, String key, String fallback) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive()) return fallback;
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        return primitive.isString() || primitive.isNumber() ? primitive.getAsString() : fallback;
    }

    public static boolean isTrue(JsonObject object, String key) {
        return bool(object, key, Boolean.TRUE);
    }

    public static boolean isFalse(JsonObject object, String key) {
        return bool(object, key, Boolean.FALSE);
    }

    public static Boolean bool(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) return null;
        return value.getAsBoolean();
    }

    private static boolean bool(JsonObject object, String key, Boolean expected) {
        return expected.equals(bool(object, key));
    }

    public static String toJson(JsonElement element) {
        return GSON.toJson(element);
    }
}

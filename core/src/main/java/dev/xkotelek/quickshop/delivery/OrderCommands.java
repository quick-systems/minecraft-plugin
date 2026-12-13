package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class OrderCommands {
    private static final Gson GSON = new Gson();

    private OrderCommands() {
    }

    public static List<String> extract(JsonElement actionsField, String nickname) throws InvalidOrderException {
        if (!Nicknames.isValid(nickname)) throw new InvalidOrderException("invalid nickname");
        if (actionsField == null || actionsField.isJsonNull()) return Collections.emptyList();
        if (!actionsField.isJsonPrimitive() || !actionsField.getAsJsonPrimitive().isString()) {
            throw new InvalidOrderException("actions is not a string");
        }
        String raw = actionsField.getAsString().trim();
        if (raw.isEmpty()) return Collections.emptyList();

        JsonElement parsed;
        try {
            parsed = GSON.fromJson(raw, JsonElement.class);
        } catch (RuntimeException e) {
            throw new InvalidOrderException("actions is not valid JSON");
        }
        if (parsed == null || !parsed.isJsonArray()) throw new InvalidOrderException("actions is not a list");

        JsonArray actions = parsed.getAsJsonArray();
        List<String> commands = new ArrayList<>();
        for (JsonElement element : actions) {
            if (!element.isJsonObject()) continue;
            JsonObject action = element.getAsJsonObject();
            if (!"command".equalsIgnoreCase(string(action, "type"))) continue;
            String command = string(action, "command");
            if (command == null) continue;
            command = substitute(command.trim(), nickname);
            if (!command.isEmpty()) commands.add(command);
        }
        return commands;
    }

    public static String substitute(String template, String nickname) {
        if (!Nicknames.isValid(nickname)) throw new IllegalArgumentException("invalid nickname");
        return template
                .replace("{{player}}", nickname)
                .replace("{player}", nickname)
                .replace("%player%", nickname);
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : null;
    }

    public static final class InvalidOrderException extends Exception {
        public InvalidOrderException(String message) {
            super(message);
        }
    }
}

package dev.xkotelek.quickshop.velocity;

import dev.xkotelek.quickshop.update.UpdateSettings;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

// The same keys and defaults as config.yml on Spigot and Paper. The proxy never
// rewrites the file, so its comments stay: a bad or missing key is reported instead.
final class VelocityConfig {
    static final String FILE = "config.yml";
    static final String TEMPLATE = "velocity-config.yml";
    static final List<String> DEFAULT_BOUGHT_MESSAGE = List.of("&lPLAYER &d&l%player%&r&l BOUGHT", "", "  &d&l%item%", "");

    final boolean debug;
    final String shopId;
    final String apiKey;
    final String serverInternalIp;
    final int checkIntervalSeconds;
    final boolean deliverToOfflinePlayers;
    final boolean broadcastBoughtMessage;
    final List<String> boughtMessage;
    final UpdateSettings updateCheck;
    final List<String> problems;

    private VelocityConfig(Map<?, ?> root, List<String> problems) {
        debug = bool(root, "debug", false, problems);
        shopId = string(root, "shopId", problems);
        apiKey = string(root, "apiKey", problems);
        Object ip = root.get("serverInternalIp");
        serverInternalIp = ip == null ? "" : ip.toString().trim();
        Object interval = root.get("checkIntervalSeconds");
        if (interval instanceof Integer) {
            checkIntervalSeconds = (Integer) interval;
        } else {
            problems.add("checkIntervalSeconds (using 5)");
            checkIntervalSeconds = 5;
        }
        deliverToOfflinePlayers = bool(root, "deliverToOfflinePlayers", true, problems);
        broadcastBoughtMessage = bool(root, "broadcastBoughtMessage", true, problems);
        boughtMessage = lines(root.get("boughtMessage"), problems);
        updateCheck = updateCheck(root.get("update-check"), problems);
        this.problems = Collections.unmodifiableList(problems);
    }

    static VelocityConfig load(Path dataDirectory) throws IOException {
        Path file = dataDirectory.resolve(FILE);
        if (!Files.exists(file)) {
            Files.createDirectories(dataDirectory);
            try (InputStream in = VelocityConfig.class.getClassLoader().getResourceAsStream(TEMPLATE)) {
                if (in == null) throw new IOException(TEMPLATE + " is missing from the jar");
                Files.copy(in, file);
            }
        }
        return parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
    }

    static VelocityConfig parse(String text) {
        List<String> problems = new ArrayList<>();
        Object root;
        try {
            root = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
        } catch (RuntimeException e) {
            String reason = String.valueOf(e.getMessage()).split("\n")[0];
            problems.add("the whole file, it is not valid YAML (" + reason + ")");
            root = null;
        }
        if (root != null && !(root instanceof Map)) {
            problems.add("the whole file, it is not a list of keys");
            root = null;
        }
        return new VelocityConfig(root == null ? Map.of() : (Map<?, ?>) root, problems);
    }

    static VelocityConfig defaults() {
        return parse(template());
    }

    static String template() {
        try (InputStream in = VelocityConfig.class.getClassLoader().getResourceAsStream(TEMPLATE)) {
            return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    boolean configured() {
        return !shopId.isEmpty() && !apiKey.isEmpty();
    }

    private static boolean bool(Map<?, ?> root, String key, boolean fallback, List<String> problems) {
        Object value = root.get(key);
        if (value instanceof Boolean) return (Boolean) value;
        problems.add(key + " (using " + fallback + ")");
        return fallback;
    }

    private static String string(Map<?, ?> root, String key, List<String> problems) {
        Object value = root.get(key);
        if (value instanceof String) return (String) value;
        problems.add(key + " (using '')");
        return "";
    }

    private static List<String> lines(Object value, List<String> problems) {
        if (!(value instanceof Iterable)) {
            problems.add("boughtMessage (using the default message)");
            return DEFAULT_BOUGHT_MESSAGE;
        }
        List<String> out = new ArrayList<>();
        for (Object line : (Iterable<?>) value) {
            if (line instanceof String || line instanceof Number || line instanceof Boolean || line instanceof Character) {
                out.add(String.valueOf(line));
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static UpdateSettings updateCheck(Object section, List<String> problems) {
        Map<?, ?> map = section instanceof Map ? (Map<?, ?>) section : Map.of();
        Object enabled = map.get("enabled");
        if (!(enabled instanceof Boolean)) {
            problems.add("update-check.enabled (using " + UpdateSettings.DEFAULT_ENABLED + ")");
            enabled = UpdateSettings.DEFAULT_ENABLED;
        }
        Object interval = map.get("interval-hours");
        double hours = interval instanceof Number ? ((Number) interval).doubleValue() : -1;
        if (Double.isNaN(hours) || hours < 0) {
            problems.add("update-check.interval-hours (using " + UpdateSettings.DEFAULT_INTERVAL_HOURS + ")");
            hours = UpdateSettings.DEFAULT_INTERVAL_HOURS;
        }
        Object download = map.get("download");
        if (!(download instanceof Boolean)) {
            problems.add("update-check.download (using " + UpdateSettings.DEFAULT_DOWNLOAD + ")");
            download = UpdateSettings.DEFAULT_DOWNLOAD;
        }
        return new UpdateSettings((Boolean) enabled, hours, (Boolean) download);
    }
}

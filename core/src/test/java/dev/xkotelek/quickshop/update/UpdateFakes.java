package dev.xkotelek.quickshop.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class UpdateFakes {
    static final String DOWNLOAD_URL = ReleaseInfo.DOWNLOAD_PREFIX + "v1.7/quickshop-1.7.jar";
    static final String ASSET_URL = "https://release-assets.githubusercontent.com/github-production-release-asset/1/quickshop-1.7.jar?sig=abc";

    // Reads the flat "key: value" lines of the fake jars. Bukkit's YamlConfiguration reads the real plugin.yml.
    static final PluginDescriptor PLUGIN_YML = new PluginDescriptor() {
        @Override
        public String file() {
            return "plugin.yml";
        }

        @Override
        public Fields read(String text) {
            Map<String, String> values = new HashMap<>();
            for (String line : text.split("\n")) {
                int colon = line.indexOf(':');
                if (colon < 0) continue;
                String value = line.substring(colon + 1).trim();
                if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) value = value.substring(1, value.length() - 1);
                values.put(line.substring(0, colon).trim(), value);
            }
            return new Fields(values.get("name"), values.get("version"), values.get("main"));
        }
    };

    private UpdateFakes() {
    }

    static final class FakeHttp implements UpdateHttp {
        final Map<String, Response> responses = new HashMap<>();
        final Map<String, IOException> failures = new HashMap<>();
        final List<String> requested = new ArrayList<>();

        FakeHttp answer(String url, int status, byte[] body) {
            responses.put(url, new Response(status, null, body));
            return this;
        }

        FakeHttp answer(String url, int status, String body) {
            return answer(url, status, body.getBytes(StandardCharsets.UTF_8));
        }

        FakeHttp redirect(String from, String to) {
            responses.put(from, new Response(302, to, null));
            return this;
        }

        FakeHttp fail(String url, IOException failure) {
            failures.put(url, failure);
            return this;
        }

        @Override
        public Response get(URL url, String accept, int maxBytes) throws IOException {
            String key = url.toString();
            requested.add(key);
            if (failures.containsKey(key)) throw failures.get(key);
            Response response = responses.get(key);
            if (response == null) return new Response(404, null, null);
            return response;
        }
    }

    static final class CapturingLogger extends Handler {
        final Logger logger;
        final List<LogRecord> records = new ArrayList<>();

        CapturingLogger() {
            logger = Logger.getAnonymousLogger();
            logger.setUseParentHandlers(false);
            logger.setLevel(Level.ALL);
            logger.addHandler(this);
        }

        List<String> messages(Level level) {
            List<String> out = new ArrayList<>();
            for (LogRecord record : records) {
                if (record.getLevel().equals(level)) out.add(record.getMessage());
            }
            return out;
        }

        String all() {
            StringBuilder out = new StringBuilder();
            for (LogRecord record : records) out.append(record.getMessage()).append('\n');
            return out.toString();
        }

        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    static final String MAIN_CLASS = "dev.xkotelek.quickshop.QuickshopPlugin";

    static byte[] jar(String pluginYml, boolean withMainClass) throws IOException {
        return jar(pluginYml, withMainClass ? MAIN_CLASS : null);
    }

    static byte[] jar(String pluginYml, String mainClass) throws IOException {
        return jar("plugin.yml", pluginYml, mainClass);
    }

    static byte[] jar(String descriptorFile, String descriptor, String mainClass) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            if (descriptor != null) {
                zip.putNextEntry(new ZipEntry(descriptorFile));
                zip.write(descriptor.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            if (mainClass != null) {
                zip.putNextEntry(new ZipEntry(mainClass.replace('.', '/') + ".class"));
                zip.write(new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    static byte[] pluginJar(String name, String version) throws IOException {
        return jar("name: " + name + "\nversion: '" + version + "'\nmain: " + MAIN_CLASS + "\n", true);
    }

    static String releaseJson(String tag, boolean draft, boolean preRelease, JsonObject... assets) {
        JsonObject release = new JsonObject();
        release.addProperty("tag_name", tag);
        release.addProperty("html_url", ReleaseInfo.RELEASES_PAGE + "/tag/" + tag);
        release.addProperty("draft", draft);
        release.addProperty("prerelease", preRelease);
        JsonArray list = new JsonArray();
        for (JsonObject asset : assets) list.add(asset);
        release.add("assets", list);
        return release.toString();
    }

    static String releaseJson(String tag, JsonObject... assets) {
        return releaseJson(tag, false, false, assets);
    }

    static JsonObject asset(String name, String url, long size, String digest) {
        JsonObject asset = new JsonObject();
        asset.addProperty("name", name);
        asset.addProperty("browser_download_url", url);
        asset.addProperty("size", size);
        asset.addProperty("state", "uploaded");
        if (digest != null) asset.addProperty("digest", digest);
        return asset;
    }

    static JsonObject jarAsset(byte[] bytes) throws IOException {
        return asset("quickshop-1.7.jar", DOWNLOAD_URL, bytes.length, "sha256:" + UpdateDownloader.sha256(bytes));
    }
}

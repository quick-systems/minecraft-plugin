package dev.xkotelek.quickshop.update;

import com.google.gson.JsonObject;
import dev.xkotelek.quickshop.delivery.Json;

// The file a platform loads the plugin from. A downloaded update is verified
// against the one the running platform reads, so each platform checks its own entry point.
public interface PluginDescriptor {
    PluginDescriptor VELOCITY = new PluginDescriptor() {
        @Override
        public String file() {
            return "velocity-plugin.json";
        }

        @Override
        public Fields read(String text) {
            JsonObject json = Json.parseObject(text);
            if (json == null) return null;
            return new Fields(Json.string(json, "id", null), Json.string(json, "version", null), Json.string(json, "main", null));
        }
    };

    String file();

    Fields read(String text) throws Exception;

    final class Fields {
        public final String name;
        public final String version;
        public final String main;

        public Fields(String name, String version, String main) {
            this.name = name;
            this.version = version;
            this.main = main;
        }
    }
}

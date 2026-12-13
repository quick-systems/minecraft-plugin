package dev.xkotelek.quickshop.update;

// The file a platform loads the plugin from. A downloaded update is verified
// against the one the running platform reads, so each platform checks its own entry point.
public interface PluginDescriptor {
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

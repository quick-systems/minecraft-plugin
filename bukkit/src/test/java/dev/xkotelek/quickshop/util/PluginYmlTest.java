package dev.xkotelek.quickshop.util;

import dev.xkotelek.quickshop.update.PluginDescriptor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginYmlTest {
    @Test
    void readsNameVersionAndMain() throws Exception {
        PluginDescriptor.Fields fields = new PluginYml().read("name: quickshop\nversion: '1.9'\nmain: a.B\n");
        assertEquals("quickshop", fields.name);
        assertEquals("1.9", fields.version);
        assertEquals("a.B", fields.main);
        assertNull(new PluginYml().read("name: quickshop\n").main);
    }

    @Test
    void brokenYamlIsRefused() {
        assertThrows(Exception.class, () -> new PluginYml().read("name: [quickshop\n"));
    }

    @Test
    void theBundledPluginYmlNamesAClassOfThisJarAndSupportsFolia() throws Exception {
        try (InputStream in = PluginYmlTest.class.getResourceAsStream("/plugin.yml")) {
            assertNotNull(in);
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            assertEquals("quickshop", yaml.getString("name"));
            assertTrue(yaml.getBoolean("folia-supported"));
            Class.forName(yaml.getString("main"), false, getClass().getClassLoader());
        }
    }

    @Test
    void theJarKeepsTheClassFileThatOlderUpdateChecksLookFor() {
        // 1.8.2 and older accept an update jar only if it contains this entry.
        assertNotNull(getClass().getClassLoader().getResource("dev/xkotelek/quickshop/quickshop.class"));
    }
}

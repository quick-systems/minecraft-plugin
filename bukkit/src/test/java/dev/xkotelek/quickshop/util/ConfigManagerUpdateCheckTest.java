package dev.xkotelek.quickshop.util;

import dev.xkotelek.quickshop.update.UpdateSettings;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigManagerUpdateCheckTest {
    @Test
    void anOldConfigGetsTheUpdateCheckDefaults() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString("shopId: 'abc'\napiKey: 'key'\ncheckIntervalSeconds: 7\n");
        assertTrue(ConfigManager.fixUpdateCheck(config));
        assertEquals(true, config.get(UpdateSettings.ENABLED_PATH));
        assertEquals(24, config.get(UpdateSettings.INTERVAL_PATH));
        assertEquals(false, config.get(UpdateSettings.DOWNLOAD_PATH));
        assertEquals("abc", config.getString("shopId"));
        assertEquals("key", config.getString("apiKey"));
        assertEquals(7, config.getInt("checkIntervalSeconds"));
        assertTrue(config.saveToString().contains("update-check:"));
    }

    @Test
    void validValuesAreLeftAlone() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString("update-check:\n  enabled: false\n  interval-hours: 0\n  download: true\n");
        assertFalse(ConfigManager.fixUpdateCheck(config));
        assertEquals(false, config.get(UpdateSettings.ENABLED_PATH));
        assertEquals(0, config.get(UpdateSettings.INTERVAL_PATH));
        assertEquals(true, config.get(UpdateSettings.DOWNLOAD_PATH));
        assertFalse(ConfigManager.updateSettings(config).enabled());
    }

    @Test
    void mistypedValuesAreRepaired() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString("update-check:\n  enabled: 'yes please'\n  interval-hours: -3\n  download: 1\n");
        assertTrue(ConfigManager.fixUpdateCheck(config));
        assertEquals(true, config.get(UpdateSettings.ENABLED_PATH));
        assertEquals(24, config.get(UpdateSettings.INTERVAL_PATH));
        assertEquals(false, config.get(UpdateSettings.DOWNLOAD_PATH));
    }

    @Test
    void aScalarSectionIsReplacedWithTheDefaults() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString("update-check: true\n");
        assertTrue(ConfigManager.fixUpdateCheck(config));
        assertEquals(true, config.get(UpdateSettings.ENABLED_PATH));
        assertEquals(24, config.get(UpdateSettings.INTERVAL_PATH));
    }

    @Test
    void theBundledConfigShipsTheDefaults() throws Exception {
        try (InputStream in = ConfigManagerUpdateCheckTest.class.getResourceAsStream("/config.yml")) {
            assertNotNull(in);
            YamlConfiguration config = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            assertEquals(true, config.get(UpdateSettings.ENABLED_PATH));
            assertEquals(24, config.get(UpdateSettings.INTERVAL_PATH));
            assertEquals(false, config.get(UpdateSettings.DOWNLOAD_PATH));
            assertFalse(ConfigManager.fixUpdateCheck(config));
        }
    }
}

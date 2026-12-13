package dev.xkotelek.quickshop.update;

import dev.xkotelek.quickshop.util.ConfigManager;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateSettingsTest {
    private static final long HOUR = 60L * 60L * 1000L;

    @Test
    void missingKeysUseTheDefaults() {
        UpdateSettings settings = ConfigManager.updateSettings(new YamlConfiguration());
        assertTrue(settings.enabled());
        assertEquals(24, settings.intervalHours());
        assertFalse(settings.download());
        assertEquals(24 * HOUR, settings.periodMillis());
    }

    @Test
    void disabledTurnsOffChecksAndDownloads() {
        YamlConfiguration config = new YamlConfiguration();
        config.set(UpdateSettings.ENABLED_PATH, false);
        config.set(UpdateSettings.DOWNLOAD_PATH, true);
        UpdateSettings settings = ConfigManager.updateSettings(config);
        assertFalse(settings.enabled());
        assertFalse(settings.download());
        assertFalse(settings.periodic());
        assertEquals(0, settings.periodMillis());
    }

    @Test
    void zeroHoursMeansStartupOnly() {
        UpdateSettings settings = new UpdateSettings(true, 0, false);
        assertTrue(settings.enabled());
        assertFalse(settings.periodic());
        assertEquals(0, settings.periodMillis());
    }

    @Test
    void intervalIsClampedToASaneRange() {
        assertEquals(HOUR, new UpdateSettings(true, 0.01, false).periodMillis());
        assertEquals(HOUR, new UpdateSettings(true, 0.5, false).periodMillis());
        assertEquals(6 * HOUR, new UpdateSettings(true, 6, false).periodMillis());
        assertEquals(720 * HOUR, new UpdateSettings(true, 100000, false).periodMillis());
        assertEquals(24 * HOUR, new UpdateSettings(true, -5, false).periodMillis());
        assertEquals(24 * HOUR, new UpdateSettings(true, Double.NaN, false).periodMillis());
    }

    @Test
    void aNonNumericIntervalFallsBackToTheDefault() {
        YamlConfiguration config = new YamlConfiguration();
        config.set(UpdateSettings.INTERVAL_PATH, "often");
        assertEquals(24, ConfigManager.updateSettings(config).intervalHours());
    }

    @Test
    void downloadNeedsToBeTurnedOn() {
        YamlConfiguration config = new YamlConfiguration();
        config.set(UpdateSettings.DOWNLOAD_PATH, true);
        assertTrue(ConfigManager.updateSettings(config).download());
    }
}

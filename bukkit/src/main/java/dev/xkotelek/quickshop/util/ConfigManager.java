package dev.xkotelek.quickshop.util;

import dev.xkotelek.quickshop.update.UpdateSettings;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Arrays;

public class ConfigManager {

    private final JavaPlugin plugin;

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void saveDefaultConfig() {
        plugin.saveDefaultConfig();
    }

    public void checkAndFixConfig() {
        FileConfiguration config = plugin.getConfig();
        boolean modified = false;

        if (!config.isSet("debug") || !config.get("debug").getClass().equals(Boolean.class)) {
            config.set("debug", false);
            modified = true;
        }

        if (!config.isSet("shopId") || !(config.get("shopId") instanceof String)) {
            config.set("shopId", "");
            modified = true;
        }

        if (!config.isSet("apiKey") || !(config.get("apiKey") instanceof String)) {
            config.set("apiKey", "");
            modified = true;
        }

        if (config.isSet("apiBaseUrl")) {
            config.set("apiBaseUrl", null);
            modified = true;
        }

        if (!config.isSet("checkIntervalSeconds") || !(config.get("checkIntervalSeconds") instanceof Integer)) {
            config.set("checkIntervalSeconds", 5);
            modified = true;
        }

        if (!config.isSet("deliverToOfflinePlayers") || !(config.get("deliverToOfflinePlayers") instanceof Boolean)) {
            config.set("deliverToOfflinePlayers", true);
            modified = true;
        }

        if (!config.isSet("broadcastBoughtMessage") || !(config.get("broadcastBoughtMessage") instanceof Boolean)) {
            config.set("broadcastBoughtMessage", true);
            modified = true;
        }

        if (!config.isSet("boughtMessage") || !(config.get("boughtMessage") instanceof Iterable<?>)) {
            config.set("boughtMessage", Arrays.asList(
                    "&lPLAYER &d&l%player%&r&l BOUGHT",
                    "",
                    "  &d&l%item%",
                    ""
            ));
            modified = true;
        }

        if (fixUpdateCheck(config)) {
            modified = true;
        }

        if (modified) {
            Bukkit.getLogger().info("quickshop | Modifying config with default values...");
            plugin.saveConfig();
            plugin.reloadConfig();
            Bukkit.getLogger().info("quickshop | Config updated.");
        } else {
            Bukkit.getLogger().info("quickshop | Config is already up-to-date.");
        }
    }

    public static UpdateSettings updateSettings(ConfigurationSection config) {
        if (config == null) return UpdateSettings.DEFAULTS;
        Object interval = config.get(UpdateSettings.INTERVAL_PATH);
        double hours = interval instanceof Number ? ((Number) interval).doubleValue() : UpdateSettings.DEFAULT_INTERVAL_HOURS;
        return new UpdateSettings(
                config.getBoolean(UpdateSettings.ENABLED_PATH, UpdateSettings.DEFAULT_ENABLED),
                hours,
                config.getBoolean(UpdateSettings.DOWNLOAD_PATH, UpdateSettings.DEFAULT_DOWNLOAD));
    }

    public static boolean fixUpdateCheck(ConfigurationSection config) {
        boolean modified = false;

        if (!config.isSet(UpdateSettings.ENABLED_PATH) || !(config.get(UpdateSettings.ENABLED_PATH) instanceof Boolean)) {
            config.set(UpdateSettings.ENABLED_PATH, UpdateSettings.DEFAULT_ENABLED);
            modified = true;
        }

        Object interval = config.isSet(UpdateSettings.INTERVAL_PATH) ? config.get(UpdateSettings.INTERVAL_PATH) : null;
        double hours = interval instanceof Number ? ((Number) interval).doubleValue() : -1;
        if (Double.isNaN(hours) || hours < 0) {
            config.set(UpdateSettings.INTERVAL_PATH, UpdateSettings.DEFAULT_INTERVAL_HOURS);
            modified = true;
        }

        if (!config.isSet(UpdateSettings.DOWNLOAD_PATH) || !(config.get(UpdateSettings.DOWNLOAD_PATH) instanceof Boolean)) {
            config.set(UpdateSettings.DOWNLOAD_PATH, UpdateSettings.DEFAULT_DOWNLOAD);
            modified = true;
        }

        return modified;
    }

}

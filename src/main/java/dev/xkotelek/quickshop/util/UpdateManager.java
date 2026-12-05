package dev.xkotelek.quickshop.util;

import com.google.gson.JsonObject;
import dev.xkotelek.quickshop.delivery.ChatText;
import dev.xkotelek.quickshop.delivery.Http;
import dev.xkotelek.quickshop.delivery.Json;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.Arrays;

public class UpdateManager {

    private final Plugin plugin;
    private final String repoOwner = "quick-systems";
    private final String repoName = "minecraft-plugin";

    public UpdateManager(Plugin plugin) {
        this.plugin = plugin;
    }

    public void checkForUpdates() {
        // 15 minutes interval (15 * 60 * 20 ticków = 18000 ticków)
        int checkInterval = 15 * 60 * 20;

        new BukkitRunnable() {
            @Override
            public void run() {
                try {
                    String apiUrl = String.format("https://api.github.com/repos/%s/%s/releases/latest", repoOwner, repoName);
                    Http.Response response = Http.get(apiUrl, "application/vnd.github+json", "UpdateChecker");

                    if (response.status != 200) {
                        plugin.getLogger().warning("quickshop | Couldn't fetch latest version.");
                        return;
                    }

                    JsonObject release = Json.parseObject(response.body);
                    String tag = release == null ? null : Json.string(release, "tag_name", null);
                    String latestVersion = tag == null ? null : ChatText.strip(tag);

                    if (latestVersion == null) {
                        plugin.getLogger().warning("quickshop | Couldn't fetch latest version.");
                        return;
                    }

                    String currentVersion = plugin.getDescription().getVersion();

                    if (isVersionOutdated(currentVersion, latestVersion)) {
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            String message = "§d§lquickshop §r§5| §aThere is a new version available!\n§c" + currentVersion + " §5-> §a" + latestVersion + "§r\n\nPlease update the plugin at §dhttps://github.com/quick-systems/minecraft-plugin§r";
                            Bukkit.getOnlinePlayers().stream()
                                    .filter(player -> player.hasPermission("quickshop.admin"))
                                    .forEach(player -> player.sendMessage(message));
                            plugin.getLogger().info(message);
                        });
                    }

                } catch (Exception e) {
                    plugin.getLogger().warning("quickshop | Couldn't fetch latest version: " + e.getMessage());
                }
            }
        }.runTaskTimerAsynchronously(plugin, 0, checkInterval);
    }

    private boolean isVersionOutdated(String currentVersion, String latestVersion) {
        int[] current = parseVersion(currentVersion);
        int[] latest = parseVersion(latestVersion);

        int length = Math.max(current.length, latest.length);
        for (int i = 0; i < length; i++) {
            int curr = i < current.length ? current[i] : 0;
            int lat = i < latest.length ? latest[i] : 0;
            if (curr < lat) return true;
            if (curr > lat) return false;
        }
        return false;
    }

    private int[] parseVersion(String version) {
        return Arrays.stream(version.replace("v", "").split("\\."))
                .mapToInt(part -> {
                    try {
                        return Integer.parseInt(part);
                    } catch (NumberFormatException e) {
                        return 0;
                    }
                })
                .toArray();
    }
}

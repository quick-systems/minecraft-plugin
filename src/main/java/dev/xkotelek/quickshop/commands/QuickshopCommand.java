package dev.xkotelek.quickshop.commands;

import com.google.gson.JsonObject;
import dev.xkotelek.quickshop.delivery.Backoff;
import dev.xkotelek.quickshop.delivery.Http;
import dev.xkotelek.quickshop.delivery.Json;
import dev.xkotelek.quickshop.QuickshopPlugin;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;

public class QuickshopCommand implements CommandExecutor {

    private static final String PREFIX = "§d§lquickshop §r§5| §r";

    private final QuickshopPlugin plugin;

    public QuickshopCommand(QuickshopPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            sender.sendMessage("§d§lquickshop §5v" + plugin.getDescription().getVersion());
            sender.sendMessage("§dby xKotelek @ https://kotelek.dev");
            sender.sendMessage("");
            sender.sendMessage("§rAvailable commands:");
            sender.sendMessage("§f/quickshop test §d- §fTest your API connection.");
            sender.sendMessage("§f/quickshop reload §d- §fReloads config.");
            sender.sendMessage("§f/quickshop help §d- §fShows help.");
            return true;
        }

        if (args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("quickshop.reload")) {
                sender.sendMessage(PREFIX + "§cYou don't have permission to do that!");
                return true;
            }
            plugin.reloadPlugin();
            sender.sendMessage(PREFIX + "The config has been reloaded.");
            return true;
        }

        if (args[0].equalsIgnoreCase("test")) {
            if (!sender.hasPermission("quickshop.test")) {
                sender.sendMessage(PREFIX + "§cYou don't have permission to do that!");
                return true;
            }
            runTest(sender);
            return true;
        }

        sender.sendMessage(PREFIX + "Unknown command. Use §d§l/quickshop help §rfor available commands.");
        return true;
    }

    private void runTest(CommandSender sender) {
        String apiKey = plugin.getConfig().getString("apiKey", "");
        String shopId = plugin.getConfig().getString("shopId", "");

        if (apiKey.isEmpty() || shopId.isEmpty()) {
            sender.sendMessage(PREFIX + "§cSet shopId and apiKey in the config first.");
            return;
        }

        final String url = QuickshopPlugin.API_BASE_URL + "/api/plugin/test?shop_id=" + Http.encode(shopId);
        final String key = apiKey;

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            String message;
            try {
                Http.Response response = Http.api("GET", url, key, null);
                JsonObject body = Json.parseObject(response.body);
                if (response.rateLimited()) {
                    long wait = Backoff.retryAfterMs(response.retryAfter, System.currentTimeMillis());
                    long seconds = Math.max(1, (wait + 999) / 1000);
                    message = PREFIX + "§cquickshop is rate limiting this shop right now. Try again in "
                            + (wait < 0 ? "a minute." : seconds == 1 ? "1 second." : seconds + " seconds.");
                } else if (response.ok() && body != null && Json.isFalse(body, "error")) {
                    message = PREFIX + "§aConnected to the API successfully.";
                } else {
                    message = PREFIX + "§cCouldn't connect. Check your shopId and apiKey.";
                }
            } catch (Exception e) {
                plugin.getLogger().warning("API test failed: " + e.getMessage());
                message = PREFIX + "§cError while testing the API. See the console for details.";
            }

            final String result = message;
            Bukkit.getScheduler().runTask(plugin, () -> sender.sendMessage(result));
        });
    }
}

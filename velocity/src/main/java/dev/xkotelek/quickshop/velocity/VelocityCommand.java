package dev.xkotelek.quickshop.velocity;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import dev.xkotelek.quickshop.delivery.QuickshopApi;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// /quickshopv, so it never hides /quickshop of the backend servers behind the proxy.
final class VelocityCommand implements SimpleCommand {
    static final String NAME = "quickshopv";
    static final String ALIAS = "qsv";
    private static final String PREFIX = "§d§lquickshop §r§5| §r";
    private static final List<String> SUBCOMMANDS = List.of("test", "reload", "help");

    private final QuickshopVelocity plugin;

    VelocityCommand(QuickshopVelocity plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            send(source, "§d§lquickshop §5v" + plugin.version() + " §5(Velocity)");
            send(source, "§dby xKotelek @ https://kotelek.dev");
            send(source, "");
            send(source, "§rAvailable commands:");
            send(source, "§f/" + NAME + " test §d- §fTest your API connection.");
            send(source, "§f/" + NAME + " reload §d- §fReloads config.");
            send(source, "§f/" + NAME + " help §d- §fShows help.");
            return;
        }

        if (args[0].equalsIgnoreCase("reload")) {
            if (!allowed(source, "quickshop.reload")) {
                send(source, PREFIX + "§cYou don't have permission to do that!");
                return;
            }
            plugin.reload();
            send(source, PREFIX + "The config has been reloaded.");
            return;
        }

        if (args[0].equalsIgnoreCase("test")) {
            if (!allowed(source, "quickshop.test")) {
                send(source, PREFIX + "§cYou don't have permission to do that!");
                return;
            }
            test(source);
            return;
        }

        send(source, PREFIX + "Unknown command. Use §d§l/" + NAME + " help §rfor available commands.");
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        String typed = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        List<String> suggestions = new ArrayList<>();
        if (args.length > 1) return suggestions;
        for (String sub : SUBCOMMANDS) {
            if (sub.startsWith(typed)) suggestions.add(sub);
        }
        return suggestions;
    }

    static boolean allowed(CommandSource source, String permission) {
        return source.hasPermission(permission) || source.hasPermission("quickshop.admin");
    }

    private void test(CommandSource source) {
        VelocityConfig config = plugin.config();
        if (!config.configured()) {
            send(source, PREFIX + "§cSet shopId and apiKey in the config first.");
            return;
        }
        plugin.runAsync(() -> {
            QuickshopApi.Connection connection = QuickshopApi.test(config.shopId, config.apiKey);
            switch (connection.status) {
                case RATE_LIMITED -> send(source, PREFIX + "§cquickshop is rate limiting this shop right now. Try again in " + connection.retryIn());
                case CONNECTED -> send(source, PREFIX + "§aConnected to the API successfully.");
                case REFUSED -> send(source, PREFIX + "§cCouldn't connect. Check your shopId and apiKey.");
                default -> {
                    plugin.logger().warn("API test failed: " + connection.error);
                    send(source, PREFIX + "§cError while testing the API. See the console for details.");
                }
            }
        });
    }

    private static void send(CommandSource source, String legacy) {
        source.sendMessage(VelocityHost.text(legacy));
    }
}

package dev.xkotelek.quickshop.util;

import dev.xkotelek.quickshop.delivery.ChatText;
import dev.xkotelek.quickshop.delivery.DeliveryEngine;
import dev.xkotelek.quickshop.delivery.DeliveryJournal;
import dev.xkotelek.quickshop.delivery.Http;
import dev.xkotelek.quickshop.delivery.QuickshopApi;
import dev.xkotelek.quickshop.delivery.ServerStats;
import dev.xkotelek.quickshop.QuickshopPlugin;
import dev.xkotelek.quickshop.scheduler.TaskScheduler;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class PurchaseManager implements DeliveryEngine.Host {
    // Long enough for a claim sent just before a stop to get its answer or time out.
    private static final long STOP_WAIT_MS = 2L * Http.TIMEOUT_MS + 1000L;

    private final QuickshopPlugin plugin;
    private final TaskScheduler scheduler;
    private final QuickshopApi api = new QuickshopApi();
    private final DeliveryEngine engine;
    private final CommandRunner commands;

    private volatile boolean debug;
    private volatile ServerStats stats;
    private String platform;
    private String version;
    private volatile List<String> boughtMessages = Collections.emptyList();

    public PurchaseManager(QuickshopPlugin plugin, TaskScheduler scheduler) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        File file = new File(plugin.getDataFolder(), "delivery-journal.json");
        DeliveryJournal journal = new DeliveryJournal(file);
        DeliveryEngine created = null;
        try {
            journal.load();
            created = new DeliveryEngine(api, this, journal, new DeliveryEngine.Settings("", true, true));
        } catch (IOException e) {
            plugin.getLogger().severe("Could not read the delivery journal at " + file.getPath() + ": " + e.getMessage()
                    + ". Fix or move the file and restart the server. Orders are not delivered until then.");
        }
        this.engine = created;
        this.commands = new CommandRunner(plugin.getLogger());
        api.stats(() -> stats);
        refreshStats();
        reload();
        debug("Delivery commands run through " + commands.mode() + ".");
    }

    // Runs on the main thread, or Folia's global region, and caches the figures the async poll
    // sends. The poll thread never touches the Bukkit API for them.
    private void refreshStats() {
        try {
            if (platform == null) {
                String name = Bukkit.getName();
                String full = Bukkit.getVersion();
                if ("CraftBukkit".equals(name) && full != null && full.contains("Spigot")) name = "Spigot";
                platform = ServerStats.describe(name, Bukkit.getBukkitVersion());
                version = plugin.getDescription().getVersion();
            }
            stats = new ServerStats(Bukkit.getOnlinePlayers().size(), Bukkit.getMaxPlayers(), platform, version);
        } catch (RuntimeException | LinkageError e) {
            debug("Could not read the player counts: " + e);
        }
    }

    public void reload() {
        debug = plugin.getConfig().getBoolean("debug");
        String rawIp = plugin.getConfig().getString("serverInternalIp", "");
        String serverIp = rawIp == null ? "" : rawIp.trim();
        api.configure(plugin.getConfig().getString("shopId", ""), plugin.getConfig().getString("apiKey", ""), serverIp);
        if (!api.configured()) {
            plugin.getLogger().warning("shopId or apiKey is not set in config.yml, so no order can be delivered. "
                    + "Copy both from the Servers page of your shop, then run /quickshop reload.");
        }
        boolean deliverToOffline = plugin.getConfig().getBoolean("deliverToOfflinePlayers", true);
        boolean broadcastBought = plugin.getConfig().getBoolean("broadcastBoughtMessage", true);
        List<String> messages = new ArrayList<>();
        for (String message : plugin.getConfig().getStringList("boughtMessage")) {
            messages.add(message == null || message.isEmpty() ? "" : ChatColor.translateAlternateColorCodes('&', message));
        }
        boughtMessages = Collections.unmodifiableList(messages);
        if (engine != null) engine.updateSettings(new DeliveryEngine.Settings(serverIp, deliverToOffline, broadcastBought));
    }

    public void pollOnce() {
        if (engine == null) return;
        if (!api.configured()) {
            debug("shopId or apiKey is not set, skipping poll.");
            return;
        }
        try {
            // The poll sends the figures cached by the last refresh; this one serves the next poll.
            scheduler.runGlobal(this::refreshStats);
        } catch (RuntimeException e) {
            debug("Could not schedule the player count refresh: " + e);
        }
        engine.poll();
    }

    public int replayJournal() {
        return engine == null ? 0 : engine.replayJournal();
    }

    public void stop() {
        if (engine != null) engine.stop(STOP_WAIT_MS);
        commands.close();
    }

    @Override
    public void runMain(Runnable task) {
        if (!plugin.isEnabled()) throw new IllegalStateException("plugin is disabled");
        scheduler.runGlobal(task);
    }

    @Override
    public void runAsync(Runnable task) {
        if (!plugin.isEnabled()) throw new IllegalStateException("plugin is disabled");
        scheduler.runAsync(task);
    }

    @Override
    public boolean isOnline(String nickname) {
        return Bukkit.getPlayerExact(nickname) != null;
    }

    @Override
    public boolean dispatch(String command) {
        return execute(command) == null;
    }

    // Vanilla commands report success to Bukkit even when they fail, so the runner reads their feedback.
    @Override
    public String execute(String command) {
        return commands.run(command);
    }

    @Override
    public void announce(String nickname, String item, boolean broadcast) {
        List<String> messages = boughtMessages;
        if (messages.isEmpty()) return;

        Player buyer = broadcast ? null : Bukkit.getPlayerExact(nickname);
        if (!broadcast && buyer == null) {
            debug("Skipping the bought message, " + nickname + " is offline.");
            return;
        }

        List<String> lines = new ArrayList<>();
        for (String template : messages) lines.add(ChatText.render(template, nickname, item));
        if (broadcast) {
            scheduler.broadcast(lines);
            return;
        }
        scheduler.runFor(buyer, () -> {
            for (String line : lines) buyer.sendMessage(line);
        });
    }

    @Override
    public void info(String message) {
        plugin.getLogger().info(message);
    }

    @Override
    public void warn(String message) {
        plugin.getLogger().warning(message);
    }

    @Override
    public void debug(String message) {
        if (debug) plugin.getLogger().info(message);
    }
}

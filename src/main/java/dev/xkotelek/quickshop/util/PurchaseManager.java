package dev.xkotelek.quickshop.util;

import dev.xkotelek.quickshop.delivery.ChatText;
import dev.xkotelek.quickshop.delivery.ClaimResult;
import dev.xkotelek.quickshop.delivery.DeliveryEngine;
import dev.xkotelek.quickshop.delivery.DeliveryJournal;
import dev.xkotelek.quickshop.delivery.Http;
import dev.xkotelek.quickshop.delivery.OrderPage;
import dev.xkotelek.quickshop.delivery.OrderPager;
import dev.xkotelek.quickshop.QuickshopPlugin;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class PurchaseManager implements DeliveryEngine.Api, DeliveryEngine.Host {
    // Long enough for a claim sent just before a stop to get its answer or time out.
    private static final long STOP_WAIT_MS = 2L * Http.TIMEOUT_MS + 1000L;

    private final QuickshopPlugin plugin;
    private final DeliveryEngine engine;

    private volatile boolean debug;
    private volatile String shopId;
    private volatile String apiKey;
    private volatile String serverIp;
    private volatile List<String> boughtMessages = Collections.emptyList();

    public PurchaseManager(QuickshopPlugin plugin) {
        this.plugin = plugin;
        File file = new File(plugin.getDataFolder(), "delivery-journal.json");
        DeliveryJournal journal = new DeliveryJournal(file);
        DeliveryEngine created = null;
        try {
            journal.load();
            created = new DeliveryEngine(this, this, journal, new DeliveryEngine.Settings("", true, true));
        } catch (IOException e) {
            plugin.getLogger().severe("Could not read the delivery journal at " + file.getPath() + ": " + e.getMessage()
                    + ". Fix or move the file and restart the server. Orders are not delivered until then.");
        }
        this.engine = created;
        reload();
    }

    public void reload() {
        debug = plugin.getConfig().getBoolean("debug");
        shopId = plugin.getConfig().getString("shopId", "");
        apiKey = plugin.getConfig().getString("apiKey", "");
        String rawIp = plugin.getConfig().getString("serverInternalIp", "");
        serverIp = rawIp == null ? "" : rawIp.trim();
        boolean deliverToOffline = plugin.getConfig().getBoolean("deliverToOfflinePlayers", true);
        boolean broadcastBought = plugin.getConfig().getBoolean("broadcastBoughtMessage", true);
        List<String> messages = new ArrayList<>();
        for (String message : plugin.getConfig().getStringList("boughtMessage")) {
            messages.add(message == null || message.isEmpty() ? "" : ChatColor.translateAlternateColorCodes('&', message));
        }
        boughtMessages = Collections.unmodifiableList(messages);
        if (engine != null) engine.updateSettings(new DeliveryEngine.Settings(serverIp, deliverToOffline, broadcastBought));
    }

    private boolean configured() {
        return shopId != null && !shopId.isEmpty() && apiKey != null && !apiKey.isEmpty();
    }

    public void pollOnce() {
        if (engine == null) return;
        if (!configured()) {
            debug("shopId or apiKey is not set, skipping poll.");
            return;
        }
        engine.poll();
    }

    public int replayJournal() {
        return engine == null ? 0 : engine.replayJournal();
    }

    public void stop() {
        if (engine != null) engine.stop(STOP_WAIT_MS);
    }

    @Override
    public OrderPage fetch(String cursor) throws Exception {
        return fetch(cursor, OrderPager.LIMITS[0]);
    }

    @Override
    public OrderPage fetch(String cursor, int limit) throws Exception {
        String url = QuickshopPlugin.API_BASE_URL + "/api/plugin/orders/undelivered?shop_id=" + Http.encode(shopId) + "&limit=" + limit;
        String ip = serverIp;
        if (ip != null && !ip.isEmpty()) url += "&ip=" + Http.encode(ip);
        if (cursor != null) url += "&cursor=" + Http.encode(cursor);
        Http.Response response = Http.api("GET", url, apiKey, null, true).throwIfRateLimited();
        if (response.truncated) return OrderPage.parseTruncated(response.status, response.body);
        return OrderPage.parse(response.status, response.body);
    }

    @Override
    public String shop() {
        return shopId;
    }

    @Override
    public ClaimResult claim(String orderId) throws Exception {
        return claim(orderId, null);
    }

    @Override
    public ClaimResult claim(String orderId, String claimToken) throws Exception {
        return claim(null, orderId, claimToken);
    }

    @Override
    public ClaimResult claim(String shop, String orderId, String claimToken) throws Exception {
        String body = ClaimResult.requestBody(shop == null || shop.isEmpty() ? shopId : shop, orderId, claimToken);
        Http.Response response = Http.api("POST", QuickshopPlugin.API_BASE_URL + "/api/plugin/orders/complete", apiKey, body).throwIfRateLimited();
        return ClaimResult.parse(response.status, response.body);
    }

    @Override
    public void runMain(Runnable task) {
        if (!plugin.isEnabled()) throw new IllegalStateException("plugin is disabled");
        Bukkit.getScheduler().runTask(plugin, task);
    }

    @Override
    public void runAsync(Runnable task) {
        if (!plugin.isEnabled()) throw new IllegalStateException("plugin is disabled");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
    }

    @Override
    public boolean isOnline(String nickname) {
        return Bukkit.getPlayerExact(nickname) != null;
    }

    @Override
    public boolean dispatch(String command) {
        return Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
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

        for (String template : messages) {
            String out = ChatText.render(template, nickname, item);
            if (broadcast) {
                Bukkit.broadcastMessage(out);
            } else {
                buyer.sendMessage(out);
            }
        }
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

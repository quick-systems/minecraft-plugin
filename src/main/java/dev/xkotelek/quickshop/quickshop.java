package dev.xkotelek.quickshop;

import dev.xkotelek.quickshop.commands.quickshopCommand;
import dev.xkotelek.quickshop.commands.quickshopTabCompleter;
import dev.xkotelek.quickshop.update.UpdateSettings;
import dev.xkotelek.quickshop.util.ConfigManager;
import dev.xkotelek.quickshop.util.PurchaseManager;
import dev.xkotelek.quickshop.util.UpdateManager;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

public final class quickshop extends JavaPlugin {
    public static final String API_BASE_URL = "https://quickshop.kotelek.dev";

    private ConfigManager configManager;
    private PurchaseManager purchaseManager;
    private UpdateManager updateManager;
    private BukkitTask pollTask;

    @Override
    public void onEnable() {
        getLogger().info("Enabling quickshop v" + getDescription().getVersion());

        configManager = new ConfigManager(this);
        configManager.saveDefaultConfig();
        configManager.checkAndFixConfig();

        purchaseManager = new PurchaseManager(this);

        PluginCommand command = getCommand("quickshop");
        if (command != null) {
            command.setExecutor(new quickshopCommand(this));
            command.setTabCompleter(new quickshopTabCompleter());
        } else {
            getLogger().severe("Command 'quickshop' is missing from plugin.yml - commands disabled.");
        }

        getServer().getScheduler().runTask(this, purchaseManager::replayJournal);
        schedulePoll();

        updateManager = UpdateManager.create(this);
        getServer().getScheduler().runTask(this, () -> updateManager.start(UpdateSettings.from(getConfig())));

        getLogger().info("Enabled quickshop v" + getDescription().getVersion());
    }

    @Override
    public void onDisable() {
        if (updateManager != null) updateManager.stop();
        if (purchaseManager != null) purchaseManager.stop();
        if (pollTask != null) {
            pollTask.cancel();
            pollTask = null;
        }
        getServer().getScheduler().cancelTasks(this);
        getLogger().info("Disabled quickshop v" + getDescription().getVersion());
    }

    public void reloadPlugin() {
        reloadConfig();
        configManager.checkAndFixConfig();
        purchaseManager.reload();
        schedulePoll();
        updateManager.reload(UpdateSettings.from(getConfig()));
    }

    private void schedulePoll() {
        if (pollTask != null) pollTask.cancel();
        long intervalTicks = Math.max(3, getConfig().getInt("checkIntervalSeconds", 5)) * 20L;
        pollTask = getServer().getScheduler().runTaskTimerAsynchronously(this, purchaseManager::pollOnce, 20L, intervalTicks);
    }

    public PurchaseManager getPurchaseManager() {
        return purchaseManager;
    }
}

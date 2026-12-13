package dev.xkotelek.quickshop;

import dev.xkotelek.quickshop.commands.QuickshopCommand;
import dev.xkotelek.quickshop.commands.QuickshopTabCompleter;
import dev.xkotelek.quickshop.delivery.QuickshopApi;
import dev.xkotelek.quickshop.scheduler.TaskScheduler;
import dev.xkotelek.quickshop.scheduler.TaskSchedulers;
import dev.xkotelek.quickshop.util.ConfigManager;
import dev.xkotelek.quickshop.util.PluginYml;
import dev.xkotelek.quickshop.util.PurchaseManager;
import dev.xkotelek.quickshop.util.UpdateManager;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class QuickshopPlugin extends JavaPlugin {
    public static final String API_BASE_URL = QuickshopApi.BASE_URL;

    private ConfigManager configManager;
    private TaskScheduler scheduler;
    private PurchaseManager purchaseManager;
    private UpdateManager updateManager;
    private TaskScheduler.Task pollTask;

    @Override
    public void onEnable() {
        configManager = new ConfigManager(this);
        configManager.saveDefaultConfig();
        configManager.checkAndFixConfig();

        scheduler = TaskSchedulers.create(this);
        purchaseManager = new PurchaseManager(this, scheduler);

        PluginCommand command = getCommand("quickshop");
        if (command != null) {
            command.setExecutor(new QuickshopCommand(this));
            command.setTabCompleter(new QuickshopTabCompleter());
        } else {
            getLogger().severe("Command 'quickshop' is missing from plugin.yml - commands disabled.");
        }

        scheduler.runGlobal(purchaseManager::replayJournal);
        schedulePoll();

        updateManager = UpdateManager.create(getDescription().getVersion(), getLogger(), getDataFolder().toPath(), new PluginYml());
        scheduler.runGlobal(() -> updateManager.start(ConfigManager.updateSettings(getConfig())));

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
        if (scheduler != null) scheduler.cancelAll();
        getLogger().info("Disabled quickshop v" + getDescription().getVersion());
    }

    public TaskScheduler scheduler() {
        return scheduler;
    }

    public void reloadPlugin() {
        reloadConfig();
        configManager.checkAndFixConfig();
        purchaseManager.reload();
        schedulePoll();
        updateManager.reload(ConfigManager.updateSettings(getConfig()));
    }

    private void schedulePoll() {
        if (pollTask != null) pollTask.cancel();
        long intervalTicks = Math.max(3, getConfig().getInt("checkIntervalSeconds", 5)) * 20L;
        pollTask = scheduler.runAsyncTimer(purchaseManager::pollOnce, 20L, intervalTicks);
    }
}

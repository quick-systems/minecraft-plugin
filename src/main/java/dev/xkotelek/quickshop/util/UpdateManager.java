package dev.xkotelek.quickshop.util;

import dev.xkotelek.quickshop.update.HttpsUpdateHttp;
import dev.xkotelek.quickshop.update.UpdateChecker;
import dev.xkotelek.quickshop.update.UpdateDownloader;
import dev.xkotelek.quickshop.update.UpdateHttp;
import dev.xkotelek.quickshop.update.UpdateScheduler;
import dev.xkotelek.quickshop.update.UpdateSettings;
import org.bukkit.plugin.Plugin;

import java.nio.file.Path;
import java.util.logging.Logger;

public class UpdateManager {

    private final UpdateChecker checker;
    private final UpdateScheduler scheduler;
    private final Logger logger;
    private volatile UpdateSettings settings = UpdateSettings.DISABLED;
    private boolean initialCheckScheduled;

    public UpdateManager(UpdateChecker checker, UpdateScheduler scheduler, Logger logger) {
        this.checker = checker;
        this.scheduler = scheduler;
        this.logger = logger;
    }

    public static UpdateManager create(Plugin plugin) {
        String version = plugin.getDescription().getVersion();
        Logger logger = plugin.getLogger();
        UpdateHttp http = new HttpsUpdateHttp("quickshop-update-check/" + version);
        Path updates = plugin.getDataFolder().toPath().resolve("updates");
        UpdateChecker checker = new UpdateChecker(version, http, logger, new UpdateDownloader(http, updates));
        return new UpdateManager(checker, new UpdateScheduler.Daemon("quickshop-update-check"), logger);
    }

    public synchronized void start(UpdateSettings newSettings) {
        apply(newSettings, true);
    }

    public synchronized void reload(UpdateSettings newSettings) {
        apply(newSettings, false);
    }

    public synchronized void stop() {
        settings = UpdateSettings.DISABLED;
        scheduler.shutdown();
    }

    public UpdateSettings settings() {
        return settings;
    }

    private void apply(UpdateSettings newSettings, boolean startup) {
        scheduler.cancelAll();
        settings = newSettings == null ? UpdateSettings.DEFAULTS : newSettings;
        if (!settings.enabled()) return;
        if (startup || !initialCheckScheduled) {
            initialCheckScheduled = true;
            scheduler.schedule(this::runCheck, 0L, 0L);
        }
        if (settings.periodic()) scheduler.schedule(this::runCheck, settings.periodMillis(), settings.periodMillis());
    }

    void runCheck() {
        try {
            checker.check(settings);
        } catch (Throwable t) {
            logger.warning("Update check failed: " + t.getClass().getSimpleName());
        }
    }
}

package dev.xkotelek.quickshop.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import dev.xkotelek.quickshop.delivery.DeliveryEngine;
import dev.xkotelek.quickshop.delivery.DeliveryJournal;
import dev.xkotelek.quickshop.delivery.Http;
import dev.xkotelek.quickshop.delivery.QuickshopApi;
import dev.xkotelek.quickshop.delivery.ServerStats;
import dev.xkotelek.quickshop.update.PluginDescriptor;
import dev.xkotelek.quickshop.util.UpdateManager;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

// Velocity reads velocity-plugin.json from the same jar that Spigot and Paper load
// through plugin.yml, and only Velocity ever loads this package.
public final class QuickshopVelocity {
    // Long enough for a claim sent just before a stop to get its answer or time out.
    private static final long STOP_WAIT_MS = 2L * Http.TIMEOUT_MS + 1000L;

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private final QuickshopApi api = new QuickshopApi();
    private volatile VelocityConfig config;
    private String version = "unknown";
    private VelocityHost host;
    private DeliveryEngine engine;
    private UpdateManager updateManager;
    private ScheduledTask pollTask;

    @Inject
    public QuickshopVelocity(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onInitialize(ProxyInitializeEvent event) {
        version = proxy.getPluginManager().fromInstance(this)
                .flatMap(container -> container.getDescription().getVersion())
                .orElse(version);
        config = readConfig();
        host = new VelocityHost(proxy, this, logger);
        api.stats(this::stats);

        Path journalFile = dataDirectory.resolve("delivery-journal.json");
        DeliveryJournal journal = new DeliveryJournal(journalFile.toFile());
        try {
            journal.load();
            engine = new DeliveryEngine(api, host, journal, new DeliveryEngine.Settings("", true, true));
        } catch (IOException e) {
            logger.error("Could not read the delivery journal at " + journalFile + ": " + e.getMessage()
                    + ". Fix or move the file and restart the proxy. Orders are not delivered until then.");
        }
        apply(config);

        CommandMeta meta = proxy.getCommandManager().metaBuilder(VelocityCommand.NAME)
                .aliases(VelocityCommand.ALIAS)
                .plugin(this)
                .build();
        proxy.getCommandManager().register(meta, new VelocityCommand(this));

        if (engine != null) host.runMain(engine::replayJournal);
        schedulePoll();

        updateManager = UpdateManager.create(version, julLogger(), dataDirectory, PluginDescriptor.VELOCITY);
        updateManager.start(config.updateCheck);

        logger.info("Enabled quickshop v" + version + " on Velocity");
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
        if (updateManager != null) updateManager.stop();
        if (pollTask != null) pollTask.cancel();
        if (engine != null) engine.stop(STOP_WAIT_MS);
        if (host != null) host.shutdown();
        logger.info("Disabled quickshop v" + version);
    }

    synchronized void reload() {
        config = readConfig();
        apply(config);
        schedulePoll();
        updateManager.reload(config.updateCheck);
    }

    VelocityConfig config() {
        return config;
    }

    String version() {
        return version;
    }

    Logger logger() {
        return logger;
    }

    void runAsync(Runnable task) {
        proxy.getScheduler().buildTask(this, task).schedule();
    }

    private VelocityConfig readConfig() {
        VelocityConfig loaded;
        try {
            loaded = VelocityConfig.load(dataDirectory);
        } catch (IOException e) {
            logger.error("Could not read " + dataDirectory.resolve(VelocityConfig.FILE) + ": " + e.getMessage() + ". Using the defaults.");
            loaded = VelocityConfig.defaults();
        }
        if (!loaded.problems.isEmpty()) {
            logger.warn("config.yml is missing or has an invalid value for: " + String.join(", ", loaded.problems)
                    + ". Fix it and run /" + VelocityCommand.NAME + " reload.");
        }
        return loaded;
    }

    private void apply(VelocityConfig current) {
        api.configure(current.shopId, current.apiKey, current.serverInternalIp);
        host.configure(current);
        if (engine != null) {
            engine.updateSettings(new DeliveryEngine.Settings(current.serverInternalIp, current.deliverToOfflinePlayers, current.broadcastBoughtMessage));
        }
    }

    private synchronized void schedulePoll() {
        if (pollTask != null) pollTask.cancel();
        long interval = Math.max(3, config.checkIntervalSeconds);
        pollTask = proxy.getScheduler().buildTask(this, this::pollOnce)
                .delay(1, TimeUnit.SECONDS)
                .repeat(interval, TimeUnit.SECONDS)
                .schedule();
    }

    // The proxy's player count and player list limit are safe to read from the poll thread.
    private ServerStats stats() {
        Integer players = null;
        Integer maxPlayers = null;
        String platform = null;
        try {
            players = proxy.getPlayerCount();
        } catch (RuntimeException | LinkageError e) {
            // left out of the poll
        }
        try {
            maxPlayers = proxy.getConfiguration().getShowMaxPlayers();
        } catch (RuntimeException | LinkageError e) {
            // left out of the poll
        }
        try {
            platform = ServerStats.describe(proxy.getVersion().getName(), proxy.getVersion().getVersion());
        } catch (RuntimeException | LinkageError e) {
            // left out of the poll
        }
        return new ServerStats(players, maxPlayers, platform, version);
    }

    private void pollOnce() {
        if (engine == null) return;
        if (!api.configured()) {
            host.debug("shopId or apiKey is not set, skipping poll.");
            return;
        }
        engine.poll();
    }

    // The update check logs through java.util.logging, so hand its lines to the proxy log.
    private java.util.logging.Logger julLogger() {
        java.util.logging.Logger jul = java.util.logging.Logger.getAnonymousLogger();
        jul.setUseParentHandlers(false);
        jul.setLevel(Level.INFO);
        jul.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.SEVERE.intValue()) {
                    logger.error(record.getMessage());
                } else if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    logger.warn(record.getMessage());
                } else {
                    logger.info(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return jul;
    }
}

package dev.xkotelek.quickshop.velocity;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import dev.xkotelek.quickshop.delivery.ChatText;
import dev.xkotelek.quickshop.delivery.DeliveryEngine;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

// Velocity has no main thread. Deliveries run on one thread of their own, so orders
// and their commands still run one after another, as on a server's main thread.
final class VelocityHost implements DeliveryEngine.Host {
    static final long COMMAND_TIMEOUT_SECONDS = 30;

    private final ProxyServer proxy;
    private final Object plugin;
    private final Logger logger;
    private final ExecutorService delivery;
    private volatile boolean enabled = true;
    private volatile boolean debug;
    private volatile List<String> boughtMessage = List.of();

    VelocityHost(ProxyServer proxy, Object plugin, Logger logger) {
        this.proxy = proxy;
        this.plugin = plugin;
        this.logger = logger;
        this.delivery = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "quickshop-delivery");
            thread.setDaemon(true);
            return thread;
        });
    }

    void configure(VelocityConfig config) {
        debug = config.debug;
        List<String> lines = new ArrayList<>();
        for (String line : config.boughtMessage) lines.add(line == null || line.isEmpty() ? "" : ChatText.colorize(line));
        boughtMessage = List.copyOf(lines);
    }

    void shutdown() {
        enabled = false;
        delivery.shutdown();
    }

    static Component text(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy);
    }

    @Override
    public void runMain(Runnable task) {
        if (!enabled) throw new IllegalStateException("plugin is disabled");
        delivery.execute(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                logger.warn("A quickshop delivery task failed", e);
            }
        });
    }

    @Override
    public void runAsync(Runnable task) {
        if (!enabled) throw new IllegalStateException("plugin is disabled");
        proxy.getScheduler().buildTask(plugin, task).schedule();
    }

    @Override
    public boolean isOnline(String nickname) {
        return proxy.getPlayer(nickname).isPresent();
    }

    @Override
    public boolean dispatch(String command) {
        try {
            Boolean found = proxy.getCommandManager().executeAsync(proxy.getConsoleCommandSource(), command)
                    .get(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return Boolean.TRUE.equals(found);
        } catch (TimeoutException e) {
            warn("The command did not finish within " + COMMAND_TIMEOUT_SECONDS + " seconds and may still be running: " + command);
            return true;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException(cause.toString(), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted");
        }
    }

    @Override
    public void announce(String nickname, String item, boolean broadcast) {
        List<String> templates = boughtMessage;
        if (templates.isEmpty()) return;

        Optional<Player> buyer = broadcast ? Optional.empty() : proxy.getPlayer(nickname);
        if (!broadcast && buyer.isEmpty()) {
            debug("Skipping the bought message, " + nickname + " is offline.");
            return;
        }

        List<Component> lines = new ArrayList<>();
        for (String template : templates) lines.add(text(ChatText.render(template, nickname, item)));
        List<CommandSource> audience = new ArrayList<>();
        if (broadcast) {
            audience.addAll(proxy.getAllPlayers());
            audience.add(proxy.getConsoleCommandSource());
        } else {
            audience.add(buyer.get());
        }
        for (CommandSource target : audience) {
            for (Component line : lines) target.sendMessage(line);
        }
    }

    @Override
    public void info(String message) {
        logger.info(message);
    }

    @Override
    public void warn(String message) {
        logger.warn(message);
    }

    @Override
    public void debug(String message) {
        if (debug) logger.info(message);
    }
}

package dev.xkotelek.quickshop.scheduler;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.concurrent.TimeUnit;

// Loaded by TaskSchedulers only on Folia. Console commands must run on the global
// region there, anything that touches a player runs on that player's region.
public final class FoliaTaskScheduler implements TaskScheduler {
    private static final long TICK_MS = 50L;

    private final Plugin plugin;
    private final Server server;
    private final GlobalRegionScheduler global;
    private final AsyncScheduler async;

    public FoliaTaskScheduler(Plugin plugin) {
        this(plugin, plugin.getServer());
    }

    FoliaTaskScheduler(Plugin plugin, Server server) {
        this.plugin = plugin;
        this.server = server;
        this.global = server.getGlobalRegionScheduler();
        this.async = server.getAsyncScheduler();
    }

    @Override
    public void runGlobal(Runnable task) {
        global.execute(plugin, task);
    }

    @Override
    public void runAsync(Runnable task) {
        async.runNow(plugin, scheduled -> task.run());
    }

    @Override
    public Task runAsyncTimer(Runnable task, long delayTicks, long periodTicks) {
        ScheduledTask scheduled = async.runAtFixedRate(plugin, ignored -> task.run(),
                Math.max(0, delayTicks) * TICK_MS, Math.max(1, periodTicks) * TICK_MS, TimeUnit.MILLISECONDS);
        return scheduled::cancel;
    }

    @Override
    public void runFor(CommandSender sender, Runnable task) {
        if (!(sender instanceof Entity)) {
            if (server.isGlobalTickThread()) {
                task.run();
            } else {
                runGlobal(task);
            }
            return;
        }
        Entity entity = (Entity) sender;
        if (server.isOwnedByCurrentRegion(entity)) {
            task.run();
            return;
        }
        // Null when the player has already left, which drops the task like an offline player.
        entity.getScheduler().run(plugin, scheduled -> task.run(), null);
    }

    // Folia's broadcastMessage only reaches permission subscribers, which leaves out every
    // player who is not an operator, so each player gets the lines on their own region.
    @Override
    public void broadcast(List<String> lines) {
        for (Player player : server.getOnlinePlayers()) {
            runFor(player, () -> {
                if (!player.hasPermission(Server.BROADCAST_CHANNEL_USERS)) return;
                for (String line : lines) player.sendMessage(line);
            });
        }
        for (String line : lines) server.getConsoleSender().sendMessage(line);
    }

    @Override
    public void cancelAll() {
        global.cancelTasks(plugin);
        async.cancelTasks(plugin);
    }
}

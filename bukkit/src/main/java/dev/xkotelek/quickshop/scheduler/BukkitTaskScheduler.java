package dev.xkotelek.quickshop.scheduler;

import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;

final class BukkitTaskScheduler implements TaskScheduler {
    private final Plugin plugin;

    BukkitTaskScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void runGlobal(Runnable task) {
        plugin.getServer().getScheduler().runTask(plugin, task);
    }

    @Override
    public void runAsync(Runnable task) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task);
    }

    @Override
    public Task runAsyncTimer(Runnable task, long delayTicks, long periodTicks) {
        BukkitTask scheduled = plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, task, delayTicks, periodTicks);
        return scheduled::cancel;
    }

    @Override
    public void runFor(CommandSender sender, Runnable task) {
        if (plugin.getServer().isPrimaryThread()) {
            task.run();
        } else {
            runGlobal(task);
        }
    }

    @Override
    public void broadcast(List<String> lines) {
        for (String line : lines) plugin.getServer().broadcastMessage(line);
    }

    @Override
    public void cancelAll() {
        plugin.getServer().getScheduler().cancelTasks(plugin);
    }
}

package dev.xkotelek.quickshop.scheduler;

import org.bukkit.command.CommandSender;

import java.util.List;

// Every task of the plugin is scheduled through this, so the same code runs on the
// Bukkit scheduler and on Folia's region schedulers.
public interface TaskScheduler {

    // The main thread, or Folia's global region, where console commands run.
    void runGlobal(Runnable task);

    void runAsync(Runnable task);

    Task runAsyncTimer(Runnable task, long delayTicks, long periodTicks);

    // The thread that owns the sender: a player's region on Folia, the main thread
    // elsewhere. Runs right away when the caller already is on that thread.
    void runFor(CommandSender sender, Runnable task);

    // Every player allowed to see broadcasts, and the console. Called on the global thread.
    void broadcast(List<String> lines);

    void cancelAll();

    interface Task {
        void cancel();
    }
}

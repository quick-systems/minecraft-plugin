package dev.xkotelek.quickshop.scheduler;

import org.bukkit.plugin.Plugin;

public final class TaskSchedulers {
    static final String FOLIA_MARKER = "io.papermc.paper.threadedregions.RegionizedServer";
    // Compiled against the Folia API and loaded by name, so other servers never load it.
    static final String FOLIA_SCHEDULER = "dev.xkotelek.quickshop.scheduler.FoliaTaskScheduler";

    private TaskSchedulers() {
    }

    public static TaskScheduler create(Plugin plugin) {
        if (!isFolia()) return new BukkitTaskScheduler(plugin);
        try {
            return (TaskScheduler) Class.forName(FOLIA_SCHEDULER).getConstructor(Plugin.class).newInstance(plugin);
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalStateException("This server runs Folia, but the Folia scheduler of quickshop could not be loaded", e);
        }
    }

    public static boolean isFolia() {
        return hasClass(FOLIA_MARKER);
    }

    static boolean hasClass(String name) {
        try {
            Class.forName(name, false, TaskSchedulers.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}

package dev.xkotelek.quickshop.update;

import org.bukkit.configuration.ConfigurationSection;

public final class UpdateSettings {
    public static final String ENABLED_PATH = "update-check.enabled";
    public static final String INTERVAL_PATH = "update-check.interval-hours";
    public static final String DOWNLOAD_PATH = "update-check.download";

    public static final boolean DEFAULT_ENABLED = true;
    public static final int DEFAULT_INTERVAL_HOURS = 24;
    public static final boolean DEFAULT_DOWNLOAD = false;
    public static final double MIN_INTERVAL_HOURS = 1;
    public static final double MAX_INTERVAL_HOURS = 24 * 30;

    private static final long HOUR_MILLIS = 60L * 60L * 1000L;

    public static final UpdateSettings DEFAULTS = new UpdateSettings(DEFAULT_ENABLED, DEFAULT_INTERVAL_HOURS, DEFAULT_DOWNLOAD);
    public static final UpdateSettings DISABLED = new UpdateSettings(false, DEFAULT_INTERVAL_HOURS, false);

    private final boolean enabled;
    private final double intervalHours;
    private final boolean download;

    public UpdateSettings(boolean enabled, double intervalHours, boolean download) {
        this.enabled = enabled;
        this.intervalHours = normalizeInterval(intervalHours);
        this.download = download;
    }

    public static UpdateSettings from(ConfigurationSection config) {
        if (config == null) return DEFAULTS;
        Object interval = config.get(INTERVAL_PATH);
        double hours = interval instanceof Number ? ((Number) interval).doubleValue() : DEFAULT_INTERVAL_HOURS;
        return new UpdateSettings(
                config.getBoolean(ENABLED_PATH, DEFAULT_ENABLED),
                hours,
                config.getBoolean(DOWNLOAD_PATH, DEFAULT_DOWNLOAD));
    }

    public static double normalizeInterval(double hours) {
        if (Double.isNaN(hours) || hours < 0) return DEFAULT_INTERVAL_HOURS;
        if (hours == 0) return 0;
        return Math.min(MAX_INTERVAL_HOURS, Math.max(MIN_INTERVAL_HOURS, hours));
    }

    public boolean enabled() {
        return enabled;
    }

    public double intervalHours() {
        return intervalHours;
    }

    public boolean download() {
        return enabled && download;
    }

    public boolean periodic() {
        return enabled && intervalHours > 0;
    }

    public long periodMillis() {
        return periodic() ? Math.round(intervalHours * HOUR_MILLIS) : 0L;
    }
}

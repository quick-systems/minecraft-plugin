package dev.xkotelek.quickshop.delivery;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;

public final class Backoff {
    public static final long MIN_DELAY_MS = 1000L;
    public static final long BASE_DELAY_MS = 5000L;
    public static final long MAX_DELAY_MS = 10L * 60L * 1000L;
    public static final long WARN_EVERY_MS = 60L * 60L * 1000L;

    private static final long NANOS_PER_MS = 1000000L;
    private static final DateTimeFormatter RFC_850 = new DateTimeFormatterBuilder()
            .appendPattern("EEEE, dd-MMM-")
            .appendValueReduced(ChronoField.YEAR, 2, 2, 1970)
            .appendPattern(" HH:mm:ss zzz")
            .toFormatter(Locale.US);
    private static final DateTimeFormatter ASCTIME = DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss yyyy", Locale.US);

    public static final class Pause {
        public final long delayMs;
        public final boolean fromHeader;
        public final boolean warn;

        Pause(long delayMs, boolean fromHeader, boolean warn) {
            this.delayMs = delayMs;
            this.fromHeader = fromHeader;
            this.warn = warn;
        }
    }

    private final LongSupplier nanos;
    private final LongSupplier wallMillis;
    private final DoubleSupplier random;

    private boolean paused;
    private long until;
    private int strikes;
    private boolean streak;
    private boolean warned;
    private long warnedAt;

    public Backoff() {
        this(System::nanoTime, System::currentTimeMillis, () -> ThreadLocalRandom.current().nextDouble());
    }

    public Backoff(LongSupplier nanos, LongSupplier wallMillis, DoubleSupplier random) {
        this.nanos = nanos;
        this.wallMillis = wallMillis;
        this.random = random;
    }

    public synchronized long remainingMs() {
        if (!paused) return 0;
        long left = until - nanos.getAsLong();
        if (left <= 0) {
            paused = false;
            return 0;
        }
        return (left + NANOS_PER_MS - 1) / NANOS_PER_MS;
    }

    public boolean ready() {
        return remainingMs() == 0;
    }

    public synchronized Pause limited(String retryAfter) {
        long now = nanos.getAsLong();
        // A 429 for a request sent before the current pause does not make the next pause longer.
        if (!paused || until - now <= 0) strikes = Math.min(strikes + 1, 30);
        long asked = retryAfterMs(retryAfter, wallMillis.getAsLong());
        long delay;
        if (asked >= 0) {
            long wait = Math.max(MIN_DELAY_MS, asked);
            // Spread the servers of one shop so they do not all come back at the same moment.
            delay = wait + (long) (jitter() * (MIN_DELAY_MS + wait / 10));
        } else {
            long ceiling = Math.min(MAX_DELAY_MS, BASE_DELAY_MS << Math.min(Math.max(0, strikes - 1), 20));
            delay = ceiling / 2 + (long) (jitter() * (ceiling / 2));
        }
        delay = Math.max(MIN_DELAY_MS, Math.min(MAX_DELAY_MS, delay));
        long end = now + delay * NANOS_PER_MS;
        if (!paused || end - until > 0) until = end;
        paused = true;
        boolean warn = !streak && (!warned || now - warnedAt >= WARN_EVERY_MS * NANOS_PER_MS);
        streak = true;
        if (warn) {
            warned = true;
            warnedAt = now;
        }
        return new Pause((until - now + NANOS_PER_MS - 1) / NANOS_PER_MS, asked >= 0, warn);
    }

    public synchronized void success() {
        strikes = 0;
        streak = false;
    }

    private double jitter() {
        double value = random.getAsDouble();
        return value < 0 || value >= 1 || Double.isNaN(value) ? 0 : value;
    }

    public static long retryAfterMs(String header, long nowMillis) {
        if (header == null) return -1;
        String value = header.trim();
        if (value.isEmpty()) return -1;
        if (value.matches("\\d+")) {
            if (value.length() > 9) return MAX_DELAY_MS;
            return Math.min(MAX_DELAY_MS, Long.parseLong(value) * 1000L);
        }
        Long at = httpDate(value.replaceAll("\\s+", " "));
        if (at == null) return -1;
        return Math.max(0, Math.min(MAX_DELAY_MS, at - nowMillis));
    }

    private static Long httpDate(String value) {
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
        } catch (DateTimeParseException ignored) {
        }
        try {
            return ZonedDateTime.parse(value, RFC_850).toInstant().toEpochMilli();
        } catch (DateTimeParseException ignored) {
        }
        try {
            return LocalDateTime.parse(value, ASCTIME).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (DateTimeParseException ignored) {
        }
        return null;
    }
}

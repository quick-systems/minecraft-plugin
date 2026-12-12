package dev.xkotelek.quickshop.delivery;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackoffTest {
    private static final long NOW = 784111777000L;

    private final AtomicLong nanos = new AtomicLong(-5000L);
    private final AtomicLong wall = new AtomicLong(NOW);
    private double random = 0.5;
    private final Backoff backoff = new Backoff(nanos::get, wall::get, () -> random);

    private void advanceMs(long ms) {
        nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(ms));
        wall.addAndGet(ms);
    }

    @Test
    void retryAfterIsReadAsSecondsOrAsAnHttpDate() {
        assertEquals(120000, Backoff.retryAfterMs("120", NOW));
        assertEquals(7000, Backoff.retryAfterMs(" 7 ", NOW));
        assertEquals(0, Backoff.retryAfterMs("0", NOW));
        assertEquals(37000, Backoff.retryAfterMs("Sun, 06 Nov 1994 08:50:14 GMT", NOW));
        assertEquals(37000, Backoff.retryAfterMs("Sunday, 06-Nov-94 08:50:14 GMT", NOW));
        assertEquals(37000, Backoff.retryAfterMs("Sun Nov  6 08:50:14 1994", NOW));
        assertEquals(0, Backoff.retryAfterMs("Sun, 06 Nov 1994 08:00:00 GMT", NOW));
    }

    @Test
    void retryAfterThatCannotBeReadIsIgnoredAndAHugeOneIsCapped() {
        assertEquals(-1, Backoff.retryAfterMs(null, NOW));
        assertEquals(-1, Backoff.retryAfterMs("", NOW));
        assertEquals(-1, Backoff.retryAfterMs("soon", NOW));
        assertEquals(-1, Backoff.retryAfterMs("-5", NOW));
        assertEquals(-1, Backoff.retryAfterMs("1.5", NOW));
        assertEquals(Backoff.MAX_DELAY_MS, Backoff.retryAfterMs("86400", NOW));
        assertEquals(Backoff.MAX_DELAY_MS, Backoff.retryAfterMs("99999999999999999999", NOW));
        assertEquals(Backoff.MAX_DELAY_MS, Backoff.retryAfterMs("Sun, 06 Nov 2095 08:49:37 GMT", NOW));
    }

    @Test
    void aPauseHonoursRetryAfterWithASmallPositiveJitterAndEnds() {
        assertTrue(backoff.ready());
        random = 0;
        Backoff.Pause pause = backoff.limited("20");
        assertEquals(20000, pause.delayMs);
        assertTrue(pause.fromHeader);
        assertFalse(backoff.ready());
        advanceMs(19999);
        assertEquals(1, backoff.remainingMs());
        advanceMs(1);
        assertTrue(backoff.ready());

        random = 0.999;
        pause = backoff.limited("20");
        assertTrue(pause.delayMs >= 20000 && pause.delayMs <= 20000 + 1000 + 2000, String.valueOf(pause.delayMs));
        advanceMs(pause.delayMs);

        random = 0;
        assertEquals(1000, backoff.limited("0").delayMs);
        advanceMs(1000);
        assertEquals(Backoff.MAX_DELAY_MS, backoff.limited("100000").delayMs);
    }

    @Test
    void withoutRetryAfterTheBackoffDoublesWithJitterUpToTenMinutes() {
        random = 0;
        long[] low = new long[12];
        for (int i = 0; i < low.length; i++) {
            low[i] = backoff.limited(null).delayMs;
            advanceMs(low[i]);
        }
        assertEquals(2500, low[0]);
        assertEquals(5000, low[1]);
        assertEquals(10000, low[2]);
        assertEquals(Backoff.MAX_DELAY_MS / 2, low[11]);

        backoff.success();
        random = 0.999999;
        long first = backoff.limited("not a number").delayMs;
        assertFalse(backoff.limited(null).delayMs > first + 1, "a 429 during a pause does not escalate it");
        assertTrue(first > 4990 && first <= 5000, String.valueOf(first));
        for (int i = 0; i < 20; i++) {
            advanceMs(backoff.remainingMs());
            assertTrue(backoff.limited(null).delayMs <= Backoff.MAX_DELAY_MS);
        }
    }

    @Test
    void concurrent429sDuringAPauseDoNotEscalateIt() {
        random = 0;
        assertEquals(2500, backoff.limited(null).delayMs);
        assertEquals(2500, backoff.limited(null).delayMs);
        advanceMs(1000);
        assertEquals(2500, backoff.limited(null).delayMs);
        advanceMs(2500);
        assertEquals(5000, backoff.limited(null).delayMs);
    }

    @Test
    void aStreakIsWarnedAboutOnceAndAtMostOnceAnHour() {
        assertTrue(backoff.limited("1").warn);
        advanceMs(2000);
        assertFalse(backoff.limited("1").warn);
        advanceMs(2000);
        assertFalse(backoff.limited(null).warn);

        backoff.success();
        advanceMs(10 * 60 * 1000);
        assertFalse(backoff.limited("1").warn);

        backoff.success();
        advanceMs(Backoff.WARN_EVERY_MS);
        assertTrue(backoff.limited("1").warn);
    }

    @Test
    void successResetsTheBackoffButNotAPauseInProgress() {
        random = 0;
        backoff.limited(null);
        advanceMs(2500);
        backoff.limited(null);
        backoff.success();
        assertFalse(backoff.ready());
        advanceMs(5000);
        assertTrue(backoff.ready());
        assertEquals(2500, backoff.limited(null).delayMs);
    }
}

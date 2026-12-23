package dev.xkotelek.quickshop.delivery;

import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerStatsTest {
    private static final Pattern PLATFORM = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9 ._()+/-]{0,39}$");
    private static final Pattern VERSION = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._+-]{0,31}$");

    @Test
    void everyKnownValueIsEncodedIntoTheQuery() {
        ServerStats stats = new ServerStats(12, 100, "Paper 1.21.4", "1.9.2+build/7");
        assertEquals("&players=12&max_players=100&platform=Paper+1.21.4&version=1.9.2%2Bbuild7", stats.query());
    }

    @Test
    void unreadableValuesAreLeftOut() {
        assertEquals("", new ServerStats(null, null, null, null).query());
        assertEquals("&players=3", new ServerStats(3, null, "   ", "!!!").query());
        assertEquals("&max_players=20&version=1.9.2", new ServerStats(-1, 20, null, "1.9.2").query());
    }

    @Test
    void countsAreCappedAtTheLimitQuickshopAccepts() {
        assertEquals("&players=100000&max_players=100000", new ServerStats(250000, Integer.MAX_VALUE, null, null).query());
        assertEquals("&players=0&max_players=0", new ServerStats(0, 0, null, null).query());
    }

    @Test
    void thePlatformIsSanitisedToWhatQuickshopAccepts() {
        assertEquals("Paper 1.21.4", ServerStats.platform("Paper 1.21.4"));
        assertEquals("Folia 1.21 (exp)", ServerStats.platform("  -Folia\t1.21  (exp)é "));
        assertEquals("Velocity 3.4.0 x", ServerStats.platform("Velocity 3.4.0; x"));
        String longName = ServerStats.platform("A very long server software name that keeps going 1.21.4");
        assertEquals(40, longName.length());
        assertTrue(PLATFORM.matcher(longName).matches());
        assertTrue(PLATFORM.matcher(ServerStats.platform("_Purpur  1.21 ")).matches());
        assertNull(ServerStats.platform("()/-"));
        assertNull(ServerStats.platform(null));
    }

    @Test
    void theVersionIsSanitisedToWhatQuickshopAccepts() {
        assertEquals("1.9.2", ServerStats.version("1.9.2"));
        assertEquals("1.10.0-beta+3", ServerStats.version("v-1.10.0-beta+3".substring(2)));
        assertEquals("1.9.2-SNAPSHOT", ServerStats.version(".1.9.2 -SNAPSHOT"));
        String longVersion = ServerStats.version("1234567890123456789012345678901234567890");
        assertEquals(32, longVersion.length());
        assertTrue(VERSION.matcher(longVersion).matches());
        assertNull(ServerStats.version("-+."));
    }

    @Test
    void theSoftwareIsDescribedWithItsGameVersion() {
        assertEquals("Paper 1.21.4", ServerStats.describe("Paper", "1.21.4-R0.1-SNAPSHOT"));
        assertEquals("Spigot 1.8.8", ServerStats.describe("Spigot", "1.8.8-R0.1-SNAPSHOT"));
        assertEquals("Velocity 3.4.0", ServerStats.describe("Velocity", "3.4.0-SNAPSHOT (git-1a2b3c4d-b450)"));
        assertEquals("Velocity 3.5.1", ServerStats.describe("Velocity", "3.5.1 (git-abc)"));
        assertEquals("Folia", ServerStats.describe("Folia", null));
        assertEquals("1.21", ServerStats.describe(null, "1.21"));
        assertNull(ServerStats.describe(" ", ""));
    }
}

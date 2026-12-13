package dev.xkotelek.quickshop.update;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionsTest {
    @Test
    void aLeadingVIsIgnored() {
        assertTrue(Versions.same("v1.6", "1.6"));
        assertTrue(Versions.same("V1.6", "1.6"));
        assertEquals("1.6", Versions.parse("v1.6").text());
    }

    @Test
    void trailingZerosAreEqual() {
        assertTrue(Versions.same("1.6", "1.6.0"));
        assertTrue(Versions.same("1.6.0.0", "v1.6"));
        assertFalse(Versions.isNewer("1.6.0", "1.6"));
    }

    @Test
    void partsCompareNumerically() {
        assertTrue(Versions.isNewer("1.10", "1.9"));
        assertTrue(Versions.isNewer("1.6.1", "1.6"));
        assertTrue(Versions.isNewer("1.7.0", "1.6.1"));
        assertTrue(Versions.isNewer("2.0", "1.99.99"));
        assertFalse(Versions.isNewer("1.6", "1.6.1"));
        assertFalse(Versions.isNewer("1.9", "1.10"));
    }

    @Test
    void aPreReleaseIsLowerThanItsRelease() {
        assertTrue(Versions.isNewer("1.7.0", "1.7.0-beta"));
        assertTrue(Versions.isNewer("1.7", "1.7.0-beta"));
        assertTrue(Versions.isNewer("1.7.0-beta", "1.6"));
        assertFalse(Versions.isNewer("1.7.0-beta", "1.7"));
        assertTrue(Versions.parse("1.7.0-beta").isPreRelease());
    }

    @Test
    void preReleasesCompareByIdentifier() {
        assertTrue(Versions.isNewer("1.7-beta", "1.7-alpha"));
        assertTrue(Versions.isNewer("1.7-beta.10", "1.7-beta.2"));
        assertTrue(Versions.isNewer("1.7-beta.1", "1.7-beta"));
        assertTrue(Versions.isNewer("1.7-rc", "1.7-1"));
    }

    @Test
    void buildMetadataIsIgnored() {
        assertTrue(Versions.same("1.7+build.5", "1.7"));
    }

    @Test
    void invalidVersionsAreRejected() {
        assertNull(Versions.parse(null));
        assertNull(Versions.parse(""));
        assertNull(Versions.parse("latest"));
        assertNull(Versions.parse("1..6"));
        assertNull(Versions.parse("1.6/../../evil"));
        assertNull(Versions.parse("1.6-"));
        assertNull(Versions.parse("99999999999"));
        assertThrows(IllegalArgumentException.class, () -> Versions.compare("1.6", "nope"));
    }
}

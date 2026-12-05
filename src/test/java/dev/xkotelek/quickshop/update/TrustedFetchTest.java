package dev.xkotelek.quickshop.update;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TrustedFetchTest {
    @Test
    void followsRedirectsBetweenAllowedHosts() throws Exception {
        UpdateFakes.FakeHttp http = new UpdateFakes.FakeHttp()
                .redirect(UpdateFakes.DOWNLOAD_URL, UpdateFakes.ASSET_URL)
                .answer(UpdateFakes.ASSET_URL, 200, "jar");
        UpdateHttp.Response response = TrustedFetch.get(http, UpdateFakes.DOWNLOAD_URL, "*/*", 100);
        assertEquals(200, response.status);
        assertEquals("jar", new String(response.body, StandardCharsets.UTF_8));
        assertEquals(2, http.requested.size());
    }

    @Test
    void aRedirectToAnotherHostIsRefused() {
        UpdateFakes.FakeHttp http = new UpdateFakes.FakeHttp()
                .redirect(UpdateFakes.DOWNLOAD_URL, "https://evil.example.com/quickshop-1.7.jar")
                .answer("https://evil.example.com/quickshop-1.7.jar", 200, "evil");
        assertThrows(TrustedFetch.UntrustedUrlException.class, () -> TrustedFetch.get(http, UpdateFakes.DOWNLOAD_URL, "*/*", 100));
        assertEquals(1, http.requested.size());
    }

    @Test
    void lookalikeHostsAreRefused() {
        assertThrows(TrustedFetch.UntrustedUrlException.class, () -> TrustedFetch.check("https://github.com.evil.example/x"));
        assertThrows(TrustedFetch.UntrustedUrlException.class, () -> TrustedFetch.check("https://evilgithub.com/x"));
        assertThrows(TrustedFetch.UntrustedUrlException.class, () -> TrustedFetch.check("https://user@github.com/x"));
        assertThrows(TrustedFetch.UntrustedUrlException.class, () -> TrustedFetch.check("https://github.com:8443/x"));
    }

    @Test
    void aDowngradeToPlainHttpIsRefused() {
        UpdateFakes.FakeHttp http = new UpdateFakes.FakeHttp()
                .redirect(UpdateFakes.DOWNLOAD_URL, "http://objects.githubusercontent.com/quickshop-1.7.jar");
        assertThrows(TrustedFetch.UntrustedUrlException.class, () -> TrustedFetch.get(http, UpdateFakes.DOWNLOAD_URL, "*/*", 100));
        assertThrows(TrustedFetch.UntrustedUrlException.class, () -> TrustedFetch.check("http://api.github.com/x"));
    }

    @Test
    void redirectLoopsStop() {
        UpdateFakes.FakeHttp http = new UpdateFakes.FakeHttp()
                .redirect("https://github.com/a", "https://github.com/b")
                .redirect("https://github.com/b", "https://github.com/a");
        assertThrows(java.io.IOException.class, () -> TrustedFetch.get(http, "https://github.com/a", "*/*", 100));
        assertEquals(TrustedFetch.MAX_REDIRECTS + 1, http.requested.size());
    }

    @Test
    void anOversizedBodyIsRefused() {
        UpdateFakes.FakeHttp http = new UpdateFakes.FakeHttp().answer("https://github.com/big", 200, new byte[101]);
        assertThrows(TrustedFetch.TooLargeException.class, () -> TrustedFetch.get(http, "https://github.com/big", "*/*", 100));
    }
}

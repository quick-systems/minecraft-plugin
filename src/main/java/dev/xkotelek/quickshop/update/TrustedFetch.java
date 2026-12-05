package dev.xkotelek.quickshop.update;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class TrustedFetch {
    public static final Set<String> ALLOWED_HOSTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "github.com",
            "api.github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com")));
    public static final int MAX_REDIRECTS = 5;

    private TrustedFetch() {
    }

    public static final class TooLargeException extends IOException {
        public TooLargeException(int maxBytes) {
            super("response is larger than " + maxBytes + " bytes");
        }
    }

    public static final class UntrustedUrlException extends IOException {
        public UntrustedUrlException(String message) {
            super(message);
        }
    }

    public static URL check(String raw) throws IOException {
        if (raw == null) throw new UntrustedUrlException("missing url");
        URL url;
        try {
            url = new URL(raw);
        } catch (MalformedURLException e) {
            throw new UntrustedUrlException("malformed url");
        }
        return check(url);
    }

    public static URL check(URL url) throws IOException {
        if (!"https".equals(url.getProtocol())) throw new UntrustedUrlException("refusing a non-https url");
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        if (!ALLOWED_HOSTS.contains(host)) throw new UntrustedUrlException("refusing host " + host);
        if (url.getUserInfo() != null) throw new UntrustedUrlException("refusing a url with credentials");
        if (url.getPort() != -1 && url.getPort() != 443) throw new UntrustedUrlException("refusing port " + url.getPort());
        return url;
    }

    public static UpdateHttp.Response get(UpdateHttp http, String start, String accept, int maxBytes) throws IOException {
        URL url = check(start);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            UpdateHttp.Response response = http.get(url, accept, maxBytes);
            if (!response.redirect()) {
                if (response.body.length > maxBytes) throw new TooLargeException(maxBytes);
                return response;
            }
            if (response.location == null || response.location.isEmpty()) throw new IOException("redirect without a location");
            URL next;
            try {
                next = new URL(url, response.location);
            } catch (MalformedURLException e) {
                throw new UntrustedUrlException("malformed redirect");
            }
            url = check(next);
        }
        throw new IOException("too many redirects");
    }
}

package dev.xkotelek.quickshop.delivery;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

public final class Http {
    public static final int MAX_BODY_BYTES = 1024 * 1024;
    public static final int TIMEOUT_MS = 10000;

    private Http() {
    }

    public static final class TooLargeException extends IOException {
        public TooLargeException(int maxBytes) {
            super("response is larger than " + maxBytes + " bytes");
        }
    }

    public static final class Response {
        public final int status;
        public final String body;
        public final boolean truncated;

        public Response(int status, String body) {
            this(status, body, false);
        }

        public Response(int status, String body, boolean truncated) {
            this.status = status;
            this.body = body;
            this.truncated = truncated;
        }

        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    public static Response api(String method, String url, String apiKey, String jsonBody) throws IOException {
        return api(method, url, apiKey, jsonBody, false);
    }

    public static Response api(String method, String url, String apiKey, String jsonBody, boolean allowTruncated) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod(method);
        connection.setRequestProperty("x-api-key", apiKey);
        connection.setRequestProperty("Accept", "application/json");
        return send(connection, jsonBody, allowTruncated);
    }

    public static Response get(String url, String accept, String userAgent) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod("GET");
        connection.setRequestProperty("Accept", accept);
        connection.setRequestProperty("User-Agent", userAgent);
        return send(connection, null, false);
    }

    private static Response send(HttpURLConnection connection, String jsonBody, boolean allowTruncated) throws IOException {
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setUseCaches(false);
        try {
            if (jsonBody != null) {
                byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            if (status >= 300 && status < 400) throw new IOException("unexpected redirect (HTTP " + status + ")");
            InputStream stream = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            if (stream == null) return new Response(status, "");
            try (InputStream in = stream) {
                if (!allowTruncated) return new Response(status, new String(readCapped(in, MAX_BODY_BYTES), StandardCharsets.UTF_8));
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                boolean truncated = readPrefix(in, MAX_BODY_BYTES, out);
                return new Response(status, new String(out.toByteArray(), StandardCharsets.UTF_8), truncated);
            }
        } finally {
            connection.disconnect();
        }
    }

    public static byte[] readCapped(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) throw new TooLargeException(maxBytes);
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    public static boolean readPrefix(InputStream in, int maxBytes, ByteArrayOutputStream out) throws IOException {
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            if (total + read > maxBytes) {
                out.write(buffer, 0, maxBytes - total);
                return true;
            }
            total += read;
            out.write(buffer, 0, read);
        }
        return false;
    }

    public static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }
}

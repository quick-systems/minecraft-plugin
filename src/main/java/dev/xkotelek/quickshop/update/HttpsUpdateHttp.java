package dev.xkotelek.quickshop.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public final class HttpsUpdateHttp implements UpdateHttp {
    public static final int CONNECT_TIMEOUT_MS = 5000;
    public static final int READ_TIMEOUT_MS = 10000;
    public static final long TOTAL_TIMEOUT_MS = 60000;

    private final String userAgent;

    public HttpsUpdateHttp(String userAgent) {
        this.userAgent = userAgent;
    }

    @Override
    public Response get(URL url, String accept, int maxBytes) throws IOException {
        if (!"https".equalsIgnoreCase(url.getProtocol())) throw new IOException("refusing a non-https url");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setUseCaches(false);
        connection.setRequestMethod("GET");
        connection.setRequestProperty("Accept", accept);
        connection.setRequestProperty("User-Agent", userAgent);
        if ("api.github.com".equalsIgnoreCase(url.getHost())) {
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        }
        try {
            int status = connection.getResponseCode();
            if (status >= 300 && status < 400) {
                return new Response(status, connection.getHeaderField("Location"), null);
            }
            long length = connection.getContentLengthLong();
            if (length > maxBytes) throw new TrustedFetch.TooLargeException(maxBytes);
            InputStream stream = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            if (stream == null) return new Response(status, null, null);
            try (InputStream in = stream) {
                return new Response(status, null, read(in, maxBytes));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] read(InputStream in, int maxBytes) throws IOException {
        long deadline = System.currentTimeMillis() + TOTAL_TIMEOUT_MS;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) throw new TrustedFetch.TooLargeException(maxBytes);
            if (System.currentTimeMillis() > deadline) throw new IOException("download took too long");
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}

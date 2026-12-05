package dev.xkotelek.quickshop.update;

import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.logging.Logger;

public final class UpdateChecker {
    public static final int MAX_RELEASE_BYTES = 1024 * 1024;

    public enum Outcome {
        DISABLED,
        FAILED,
        UP_TO_DATE,
        UPDATE_AVAILABLE
    }

    private final String installedVersion;
    private final UpdateHttp http;
    private final Logger logger;
    private final UpdateDownloader downloader;
    private final Set<String> announced = new HashSet<>();
    private final Set<String> downloaded = new HashSet<>();
    private boolean upToDateLogged;

    public UpdateChecker(String installedVersion, UpdateHttp http, Logger logger, UpdateDownloader downloader) {
        this.installedVersion = installedVersion;
        this.http = http;
        this.logger = logger;
        this.downloader = downloader;
    }

    public synchronized Outcome check(UpdateSettings settings) {
        if (settings == null || !settings.enabled()) return Outcome.DISABLED;
        try {
            return run(settings);
        } catch (Exception e) {
            logger.warning("Update check failed: " + reason(e));
            return Outcome.FAILED;
        }
    }

    private Outcome run(UpdateSettings settings) throws Exception {
        Versions.Version installed = Versions.parse(installedVersion);
        if (installed == null) throw new IllegalStateException("installed version " + installedVersion + " is not a release version");

        UpdateHttp.Response response = TrustedFetch.get(http, ReleaseInfo.LATEST_URL, "application/vnd.github+json", MAX_RELEASE_BYTES);
        if (response.status == 404) throw new IllegalStateException("no published release found");
        if (response.status == 403 || response.status == 429) throw new IllegalStateException("GitHub rate limit reached, retrying later");
        if (response.status != 200) throw new IllegalStateException("GitHub answered HTTP " + response.status);

        ReleaseInfo release = ReleaseInfo.parse(new String(response.body, StandardCharsets.UTF_8));
        if (release == null) throw new IllegalStateException("unreadable release data");

        if (!release.official() || release.version.compareTo(installed) <= 0) {
            if (!upToDateLogged) {
                logger.info("quickshop is up to date (installed " + installed.text() + ", latest release " + release.version.text() + ").");
                upToDateLogged = true;
            }
            return Outcome.UP_TO_DATE;
        }

        upToDateLogged = false;
        String latest = release.version.text();
        if (announced.add(latest)) {
            logger.info("An update for quickshop is available.");
            logger.info("Installed version: " + installed.text());
            logger.info("Latest version: " + latest);
            logger.info("Release: " + release.htmlUrl);
            if (!settings.download()) logger.info("Download the jar from the release page and replace it manually.");
        }
        if (settings.download() && downloader != null) download(release);
        return Outcome.UPDATE_AVAILABLE;
    }

    private void download(ReleaseInfo release) {
        String latest = release.version.text();
        if (downloaded.contains(latest)) return;
        try {
            UpdateDownloader.Result result = downloader.download(release);
            downloaded.add(latest);
            String where = result.path.toAbsolutePath().toString();
            if (result.outcome == UpdateDownloader.Outcome.ALREADY_PRESENT) {
                logger.info("quickshop " + latest + " is already downloaded and verified: " + where);
            } else {
                logger.info("Downloaded and verified quickshop " + latest + ": " + where);
            }
            logger.info("The running jar was not changed. To activate the update, stop the server, replace the quickshop jar in the plugins folder with this file and start the server again.");
        } catch (Exception e) {
            logger.warning("Update download failed: " + reason(e));
        }
    }

    static String reason(Exception e) {
        if (e instanceof SocketTimeoutException) return "GitHub did not answer in time";
        if (e instanceof UnknownHostException) return "cannot resolve " + e.getMessage();
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }
}

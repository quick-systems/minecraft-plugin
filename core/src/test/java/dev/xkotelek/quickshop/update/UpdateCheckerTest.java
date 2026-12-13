package dev.xkotelek.quickshop.update;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateCheckerTest {
    private static final UpdateSettings CHECK_ONLY = new UpdateSettings(true, 24, false);
    private static final UpdateSettings WITH_DOWNLOAD = new UpdateSettings(true, 24, true);

    @TempDir
    Path dataFolder;

    private final UpdateFakes.CapturingLogger log = new UpdateFakes.CapturingLogger();

    private UpdateChecker checker(String installed, UpdateFakes.FakeHttp http) {
        return new UpdateChecker(installed, http, log.logger, new UpdateDownloader(http, dataFolder.resolve("updates"), UpdateFakes.PLUGIN_YML));
    }

    private UpdateFakes.FakeHttp latest(String json) {
        return new UpdateFakes.FakeHttp().answer(ReleaseInfo.LATEST_URL, 200, json);
    }

    @Test
    void disabledMakesNoRequest() {
        UpdateFakes.FakeHttp http = latest(UpdateFakes.releaseJson("v1.7"));
        UpdateChecker checker = checker("1.6", http);
        assertEquals(UpdateChecker.Outcome.DISABLED, checker.check(new UpdateSettings(false, 24, true)));
        assertEquals(UpdateChecker.Outcome.DISABLED, checker.check(UpdateSettings.DISABLED));
        assertTrue(http.requested.isEmpty());
        assertTrue(log.records.isEmpty());
    }

    @Test
    void upToDateLogsOneShortLine() {
        UpdateFakes.FakeHttp http = latest(UpdateFakes.releaseJson("v1.6"));
        UpdateChecker checker = checker("1.6", http);
        assertEquals(UpdateChecker.Outcome.UP_TO_DATE, checker.check(CHECK_ONLY));
        List<String> info = log.messages(Level.INFO);
        assertEquals(1, info.size());
        assertTrue(info.get(0).contains("up to date"));
        assertEquals(1, http.requested.size());
        assertEquals(ReleaseInfo.LATEST_URL, http.requested.get(0));
    }

    @Test
    void trailingZeroReleaseIsNotAnUpdate() {
        assertEquals(UpdateChecker.Outcome.UP_TO_DATE, checker("1.6", latest(UpdateFakes.releaseJson("v1.6.0"))).check(CHECK_ONLY));
    }

    @Test
    void aNewerReleaseIsAnnouncedOnTheConsole() {
        UpdateChecker checker = checker("1.6", latest(UpdateFakes.releaseJson("v1.10")));
        assertEquals(UpdateChecker.Outcome.UPDATE_AVAILABLE, checker.check(CHECK_ONLY));
        String all = log.all();
        assertTrue(all.contains("update for quickshop is available"));
        assertTrue(all.contains("Installed version: 1.6"));
        assertTrue(all.contains("Latest version: 1.10"));
        assertTrue(all.contains("Release: https://github.com/quick-systems/minecraft-plugin/releases/tag/v1.10"));
        assertTrue(log.messages(Level.WARNING).isEmpty());
    }

    @Test
    void anUpdateIsAnnouncedOncePerVersion() {
        UpdateFakes.FakeHttp http = latest(UpdateFakes.releaseJson("v1.7"));
        UpdateChecker checker = checker("1.6", http);
        checker.check(CHECK_ONLY);
        int afterFirst = log.records.size();
        checker.check(CHECK_ONLY);
        checker.check(CHECK_ONLY);
        assertEquals(afterFirst, log.records.size());
        assertEquals(3, http.requested.size());

        http.answer(ReleaseInfo.LATEST_URL, 200, UpdateFakes.releaseJson("v1.8"));
        checker.check(CHECK_ONLY);
        assertTrue(log.all().contains("Latest version: 1.8"));
        assertEquals(afterFirst * 2, log.records.size());
    }

    @Test
    void anOlderReleaseIsNotAnUpdate() {
        assertEquals(UpdateChecker.Outcome.UP_TO_DATE, checker("1.7-SNAPSHOT", latest(UpdateFakes.releaseJson("v1.6"))).check(CHECK_ONLY));
        assertEquals(UpdateChecker.Outcome.UPDATE_AVAILABLE, checker("1.7-SNAPSHOT", latest(UpdateFakes.releaseJson("v1.7"))).check(CHECK_ONLY));
    }

    @Test
    void draftsAndPreReleasesAreIgnored() {
        assertEquals(UpdateChecker.Outcome.UP_TO_DATE,
                checker("1.6", latest(UpdateFakes.releaseJson("v1.7", false, true))).check(CHECK_ONLY));
        assertEquals(UpdateChecker.Outcome.UP_TO_DATE,
                checker("1.6", latest(UpdateFakes.releaseJson("v1.7", true, false))).check(CHECK_ONLY));
        assertFalse(log.all().contains("available"));
    }

    @Test
    void failuresLogOneShortWarningAndNeverThrow() {
        UpdateFakes.FakeHttp http = new UpdateFakes.FakeHttp().fail(ReleaseInfo.LATEST_URL, new SocketTimeoutException("Read timed out"));
        assertEquals(UpdateChecker.Outcome.FAILED, checker("1.6", http).check(CHECK_ONLY));
        assertEquals(1, log.records.size());
        assertEquals("Update check failed: GitHub did not answer in time", log.messages(Level.WARNING).get(0));
    }

    @Test
    void errorStatusesAndBadBodiesAreFailures() {
        assertEquals(UpdateChecker.Outcome.FAILED, checker("1.6", new UpdateFakes.FakeHttp()).check(CHECK_ONLY));
        assertEquals(UpdateChecker.Outcome.FAILED, checker("1.6", new UpdateFakes.FakeHttp().answer(ReleaseInfo.LATEST_URL, 403, "{}")).check(CHECK_ONLY));
        assertEquals(UpdateChecker.Outcome.FAILED, checker("1.6", latest("<html>")).check(CHECK_ONLY));
        assertEquals(UpdateChecker.Outcome.FAILED, checker("1.6", latest("{\"tag_name\":\"latest\"}")).check(CHECK_ONLY));
        assertEquals(UpdateChecker.Outcome.FAILED, checker("${project.version}", latest(UpdateFakes.releaseJson("v1.7"))).check(CHECK_ONLY));
        assertEquals(5, log.messages(Level.WARNING).size());
        assertTrue(log.messages(Level.INFO).isEmpty());
    }

    @Test
    void aForeignReleaseLinkIsReplacedWithTheOfficialOne() {
        String json = "{\"tag_name\":\"v1.7\",\"html_url\":\"https://evil.example/x\",\"assets\":[]}";
        checker("1.6", latest(json)).check(CHECK_ONLY);
        assertTrue(log.all().contains("Release: https://github.com/quick-systems/minecraft-plugin/releases/tag/v1.7"));
        assertFalse(log.all().contains("evil"));
    }

    @Test
    void downloadIsOffByDefault() throws IOException {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        UpdateFakes.FakeHttp http = latest(UpdateFakes.releaseJson("v1.7", UpdateFakes.jarAsset(jar)))
                .answer(UpdateFakes.DOWNLOAD_URL, 200, jar);
        checker("1.6", http).check(UpdateSettings.DEFAULTS);
        assertEquals(1, http.requested.size());
        assertFalse(Files.exists(dataFolder.resolve("updates")));
    }

    @Test
    void downloadOnceAndTellTheAdminToSwapTheJarByHand() throws IOException {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        UpdateFakes.FakeHttp http = latest(UpdateFakes.releaseJson("v1.7", UpdateFakes.jarAsset(jar)))
                .redirect(UpdateFakes.DOWNLOAD_URL, UpdateFakes.ASSET_URL)
                .answer(UpdateFakes.ASSET_URL, 200, jar);
        UpdateChecker checker = checker("1.6", http);
        assertEquals(UpdateChecker.Outcome.UPDATE_AVAILABLE, checker.check(WITH_DOWNLOAD));
        Path file = dataFolder.resolve("updates").resolve("quickshop-1.7.jar");
        assertTrue(Files.isRegularFile(file));
        String all = log.all();
        assertTrue(all.contains(file.toAbsolutePath().toString()));
        assertTrue(all.contains("stop the server, replace the quickshop jar"));
        assertTrue(log.messages(Level.WARNING).isEmpty());

        checker.check(WITH_DOWNLOAD);
        assertEquals(4, http.requested.size());
    }

    @Test
    void aRejectedDownloadLogsOneWarning() throws IOException {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        byte[] tampered = UpdateFakes.pluginJar("quickshop", "1.7.0");
        UpdateFakes.FakeHttp http = latest(UpdateFakes.releaseJson("v1.7", UpdateFakes.jarAsset(jar)))
                .answer(UpdateFakes.DOWNLOAD_URL, 200, tampered);
        assertEquals(UpdateChecker.Outcome.UPDATE_AVAILABLE, checker("1.6", http).check(WITH_DOWNLOAD));
        List<String> warnings = log.messages(Level.WARNING);
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).startsWith("Update download failed"));
        assertFalse(Files.exists(dataFolder.resolve("updates").resolve("quickshop-1.7.jar")));
    }
}

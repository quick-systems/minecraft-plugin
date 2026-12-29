package dev.xkotelek.quickshop.update;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateDownloaderTest {
    @TempDir
    Path dataFolder;

    private Path updates() {
        return dataFolder.resolve("updates");
    }

    private ReleaseInfo release(JsonObject asset) {
        return ReleaseInfo.parse(UpdateFakes.releaseJson("v1.7", asset));
    }

    private UpdateFakes.FakeHttp serving(byte[] jar) {
        return new UpdateFakes.FakeHttp()
                .redirect(UpdateFakes.DOWNLOAD_URL, UpdateFakes.ASSET_URL)
                .answer(UpdateFakes.ASSET_URL, 200, jar);
    }

    private void assertNothingWritten() throws IOException {
        if (!Files.exists(updates())) return;
        try (Stream<Path> files = Files.list(updates())) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void aVerifiedJarLandsInTheUpdatesFolder() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        UpdateDownloader downloader = new UpdateDownloader(serving(jar), updates(), UpdateFakes.PLUGIN_YML);
        UpdateDownloader.Result result = downloader.download(release(UpdateFakes.jarAsset(jar)));
        assertEquals(UpdateDownloader.Outcome.DOWNLOADED, result.outcome);
        assertEquals(updates().resolve("quickshop-1.7.jar"), result.path);
        assertArrayEquals(jar, Files.readAllBytes(result.path));
        assertFalse(Files.exists(updates().resolve("quickshop-1.7.jar.part")));
    }

    @Test
    void anAlreadyVerifiedFileIsNotDownloadedAgain() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        Files.createDirectories(updates());
        Files.write(updates().resolve("quickshop-1.7.jar"), jar);
        UpdateFakes.FakeHttp http = serving(jar);
        UpdateDownloader.Result result = new UpdateDownloader(http, updates(), UpdateFakes.PLUGIN_YML).download(release(UpdateFakes.jarAsset(jar)));
        assertEquals(UpdateDownloader.Outcome.ALREADY_PRESENT, result.outcome);
        assertTrue(http.requested.isEmpty());
    }

    @Test
    void aBrokenExistingFileIsReplaced() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        Files.createDirectories(updates());
        Files.write(updates().resolve("quickshop-1.7.jar"), "broken".getBytes(StandardCharsets.UTF_8));
        UpdateDownloader.Result result = new UpdateDownloader(serving(jar), updates(), UpdateFakes.PLUGIN_YML).download(release(UpdateFakes.jarAsset(jar)));
        assertEquals(UpdateDownloader.Outcome.DOWNLOADED, result.outcome);
        assertArrayEquals(jar, Files.readAllBytes(result.path));
    }

    @Test
    void aDigestMismatchIsRejected() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        byte[] other = UpdateFakes.pluginJar("quickshop", "1.7.0");
        JsonObject asset = UpdateFakes.asset("quickshop-1.7.jar", UpdateFakes.DOWNLOAD_URL, jar.length,
                "sha256:" + UpdateDownloader.sha256(other));
        UpdateDownloader downloader = new UpdateDownloader(serving(jar), updates(), UpdateFakes.PLUGIN_YML);
        IOException failure = assertThrows(UpdateDownloader.VerificationException.class, () -> downloader.download(release(asset)));
        assertTrue(failure.getMessage().contains("SHA-256"));
        assertNothingWritten();
    }

    @Test
    void anUnknownDigestAlgorithmIsRejected() {
        assertThrows(UpdateDownloader.VerificationException.class,
                () -> UpdateDownloader.checkDigest(new byte[]{1}, "md5:00112233445566778899aabbccddeeff"));
        assertThrows(UpdateDownloader.VerificationException.class,
                () -> UpdateDownloader.checkDigest(new byte[]{1}, "sha256:xyz"));
    }

    @Test
    void aMissingDigestIsRefused() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        JsonObject asset = UpdateFakes.asset("quickshop-1.7.jar", UpdateFakes.DOWNLOAD_URL, jar.length, null);
        UpdateDownloader downloader = new UpdateDownloader(serving(jar), updates(), UpdateFakes.PLUGIN_YML);
        assertThrows(UpdateDownloader.VerificationException.class, () -> downloader.download(release(asset)));
        assertFalse(Files.exists(updates().resolve("quickshop-1.7.jar")));
    }

    @Test
    void aFileThatIsNotAJarIsRejected() throws Exception {
        byte[] html = "<html>not a jar</html>".getBytes(StandardCharsets.UTF_8);
        UpdateDownloader downloader = new UpdateDownloader(serving(html), updates(), UpdateFakes.PLUGIN_YML);
        assertThrows(UpdateDownloader.VerificationException.class, () -> downloader.download(release(UpdateFakes.jarAsset(html))));
        assertNothingWritten();
    }

    @Test
    void aJarWithoutPluginYmlIsRejected() throws Exception {
        byte[] jar = UpdateFakes.jar(null, true);
        UpdateDownloader downloader = new UpdateDownloader(serving(jar), updates(), UpdateFakes.PLUGIN_YML);
        assertThrows(UpdateDownloader.VerificationException.class, () -> downloader.download(release(UpdateFakes.jarAsset(jar))));
        assertNothingWritten();
    }

    @Test
    void aJarOfAnotherPluginIsRejected() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("Essentials", "1.7");
        UpdateDownloader downloader = new UpdateDownloader(serving(jar), updates(), UpdateFakes.PLUGIN_YML);
        IOException failure = assertThrows(UpdateDownloader.VerificationException.class, () -> downloader.download(release(UpdateFakes.jarAsset(jar))));
        assertTrue(failure.getMessage().contains("not the quickshop plugin"));
        assertNothingWritten();
    }

    @Test
    void aJarWithoutTheMainClassFromItsPluginYmlIsRejected() throws Exception {
        for (byte[] jar : new byte[][]{
                UpdateFakes.jar("name: quickshop\nversion: '1.7'\nmain: " + UpdateFakes.MAIN_CLASS + "\n", false),
                UpdateFakes.jar("name: quickshop\nversion: '1.7'\n", true),
                UpdateFakes.jar("name: quickshop\nversion: '1.7'\nmain: ../evil\n", "../evil")}) {
            UpdateDownloader downloader = new UpdateDownloader(serving(jar), updates(), UpdateFakes.PLUGIN_YML);
            IOException failure = assertThrows(UpdateDownloader.VerificationException.class, () -> downloader.download(release(UpdateFakes.jarAsset(jar))));
            assertTrue(failure.getMessage().contains("main class"), failure.getMessage());
            assertNothingWritten();
        }
    }

    @Test
    void aRenamedMainClassIsAcceptedBecauseItIsReadFromPluginYml() throws Exception {
        byte[] jar = UpdateFakes.jar("name: quickshop\nversion: '1.7'\nmain: dev.xkotelek.quickshop.SomeFutureName\n", "dev.xkotelek.quickshop.SomeFutureName");
        UpdateDownloader.Result result = new UpdateDownloader(serving(jar), updates(), UpdateFakes.PLUGIN_YML).download(release(UpdateFakes.jarAsset(jar)));
        assertEquals(UpdateDownloader.Outcome.DOWNLOADED, result.outcome);
    }

    private static final String VELOCITY_MAIN = "dev.xkotelek.quickshop.velocity.QuickshopVelocity";

    private static byte[] velocityJar(String json) throws IOException {
        return UpdateFakes.jar("velocity-plugin.json", json, VELOCITY_MAIN);
    }

    @Test
    void aProxyVerifiesVelocityPluginJson() throws Exception {
        byte[] jar = velocityJar("{\"id\":\"quickshop\",\"version\":\"1.7\",\"main\":\"" + VELOCITY_MAIN + "\"}");
        UpdateDownloader.Result result = new UpdateDownloader(serving(jar), updates(), PluginDescriptor.VELOCITY).download(release(UpdateFakes.jarAsset(jar)));
        assertEquals(UpdateDownloader.Outcome.DOWNLOADED, result.outcome);
        assertArrayEquals(jar, Files.readAllBytes(result.path));
    }

    @Test
    void aProxyRejectsAJarWithoutVelocityPluginJson() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        UpdateDownloader downloader = new UpdateDownloader(serving(jar), updates(), PluginDescriptor.VELOCITY);
        IOException failure = assertThrows(UpdateDownloader.VerificationException.class, () -> downloader.download(release(UpdateFakes.jarAsset(jar))));
        assertTrue(failure.getMessage().contains("velocity-plugin.json"), failure.getMessage());
        assertNothingWritten();
    }

    @Test
    void aProxyRejectsAWrongOrUnreadableVelocityPluginJson() throws Exception {
        String[][] cases = {
                {"{\"id\":\"other\",\"version\":\"1.7\",\"main\":\"" + VELOCITY_MAIN + "\"}", "not the quickshop plugin"},
                {"{\"id\":\"quickshop\",\"version\":\"1.6\",\"main\":\"" + VELOCITY_MAIN + "\"}", "version"},
                {"{\"id\":\"quickshop\",\"version\":\"1.7\",\"main\":\"../evil\"}", "main class"},
                {"not json", "unreadable velocity-plugin.json"}};
        for (String[] item : cases) {
            byte[] jar = velocityJar(item[0]);
            UpdateDownloader downloader = new UpdateDownloader(serving(jar), updates(), PluginDescriptor.VELOCITY);
            IOException failure = assertThrows(UpdateDownloader.VerificationException.class, () -> downloader.download(release(UpdateFakes.jarAsset(jar))));
            assertTrue(failure.getMessage().contains(item[1]), failure.getMessage());
            assertNothingWritten();
        }
    }

    @Test
    void aJarWithTheWrongVersionIsRejected() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.6");
        UpdateDownloader downloader = new UpdateDownloader(serving(jar), updates(), UpdateFakes.PLUGIN_YML);
        IOException failure = assertThrows(UpdateDownloader.VerificationException.class, () -> downloader.download(release(UpdateFakes.jarAsset(jar))));
        assertTrue(failure.getMessage().contains("version"));
        assertNothingWritten();
    }

    @Test
    void aRedirectToADisallowedHostIsRejected() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        UpdateFakes.FakeHttp http = new UpdateFakes.FakeHttp()
                .redirect(UpdateFakes.DOWNLOAD_URL, "https://cdn.evil.example/quickshop-1.7.jar")
                .answer("https://cdn.evil.example/quickshop-1.7.jar", 200, jar);
        UpdateDownloader downloader = new UpdateDownloader(http, updates(), UpdateFakes.PLUGIN_YML);
        assertThrows(TrustedFetch.UntrustedUrlException.class, () -> downloader.download(release(UpdateFakes.jarAsset(jar))));
        assertEquals(1, http.requested.size());
        assertNothingWritten();
    }

    @Test
    void anAssetOutsideTheOfficialReleaseIsRejected() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        JsonObject asset = UpdateFakes.asset("quickshop-1.7.jar",
                "https://github.com/someone-else/minecraft-plugin/releases/download/v1.7/quickshop-1.7.jar", jar.length, null);
        UpdateFakes.FakeHttp http = serving(jar);
        assertThrows(UpdateDownloader.VerificationException.class, () -> new UpdateDownloader(http, updates(), UpdateFakes.PLUGIN_YML).download(release(asset)));
        assertTrue(http.requested.isEmpty());
    }

    @Test
    void anAnnouncedSizeOverTheCapIsRejectedBeforeDownloading() throws Exception {
        JsonObject asset = UpdateFakes.asset("quickshop-1.7.jar", UpdateFakes.DOWNLOAD_URL, UpdateDownloader.MAX_JAR_BYTES + 1L, null);
        UpdateFakes.FakeHttp http = serving(new byte[1]);
        assertThrows(TrustedFetch.TooLargeException.class, () -> new UpdateDownloader(http, updates(), UpdateFakes.PLUGIN_YML).download(release(asset)));
        assertTrue(http.requested.isEmpty());
    }

    @Test
    void aBodyOverTheCapIsRejected() throws Exception {
        byte[] huge = new byte[UpdateDownloader.MAX_JAR_BYTES + 1];
        JsonObject asset = UpdateFakes.asset("quickshop-1.7.jar", UpdateFakes.DOWNLOAD_URL, -1, null);
        UpdateDownloader downloader = new UpdateDownloader(serving(huge), updates(), UpdateFakes.PLUGIN_YML);
        assertThrows(TrustedFetch.TooLargeException.class, () -> downloader.download(release(asset)));
        assertNothingWritten();
    }

    @Test
    void aSizeDifferentFromTheReleaseIsRejected() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        JsonObject asset = UpdateFakes.asset("quickshop-1.7.jar", UpdateFakes.DOWNLOAD_URL, jar.length + 5L, null);
        UpdateDownloader downloader = new UpdateDownloader(serving(jar), updates(), UpdateFakes.PLUGIN_YML);
        assertThrows(UpdateDownloader.VerificationException.class, () -> downloader.download(release(asset)));
    }

    @Test
    void aReleaseWithoutTheJarAssetIsRejected() throws Exception {
        JsonObject asset = UpdateFakes.asset("source.zip", UpdateFakes.DOWNLOAD_URL, 10, null);
        assertThrows(UpdateDownloader.VerificationException.class,
                () -> new UpdateDownloader(new UpdateFakes.FakeHttp(), updates(), UpdateFakes.PLUGIN_YML).download(release(asset)));
    }

    @Test
    void preReleasesAreNeverDownloaded() throws Exception {
        byte[] jar = UpdateFakes.pluginJar("quickshop", "1.7");
        ReleaseInfo release = ReleaseInfo.parse(UpdateFakes.releaseJson("v1.7", false, true, UpdateFakes.jarAsset(jar)));
        UpdateFakes.FakeHttp http = serving(jar);
        assertThrows(UpdateDownloader.VerificationException.class, () -> new UpdateDownloader(http, updates(), UpdateFakes.PLUGIN_YML).download(release));
        assertTrue(http.requested.isEmpty());
    }
}

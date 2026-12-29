package dev.xkotelek.quickshop.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

public final class UpdateDownloader {
    public static final int MAX_JAR_BYTES = 10 * 1024 * 1024;
    public static final int MAX_DESCRIPTOR_BYTES = 64 * 1024;
    public static final long MAX_UNPACKED_BYTES = 64L * 1024 * 1024;
    public static final int MAX_ENTRIES = 10000;
    public static final String PLUGIN_NAME = "quickshop";

    private static final Pattern CLASS_NAME = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*");

    private final UpdateHttp http;
    private final Path updatesDir;
    private final PluginDescriptor descriptor;

    public UpdateDownloader(UpdateHttp http, Path updatesDir, PluginDescriptor descriptor) {
        this.http = http;
        this.updatesDir = updatesDir;
        this.descriptor = descriptor;
    }

    public enum Outcome {
        DOWNLOADED,
        ALREADY_PRESENT
    }

    public static final class Result {
        public final Outcome outcome;
        public final Path path;

        Result(Outcome outcome, Path path) {
            this.outcome = outcome;
            this.path = path;
        }
    }

    public static final class VerificationException extends IOException {
        public VerificationException(String message) {
            super(message);
        }
    }

    public Result download(ReleaseInfo release) throws IOException {
        if (!release.official()) throw new VerificationException("the release is a draft or a pre-release");
        ReleaseInfo.Asset asset = release.jarAsset();
        if (asset == null) throw new VerificationException("the release has no " + release.jarName());
        if (asset.downloadUrl == null || !asset.downloadUrl.startsWith(ReleaseInfo.DOWNLOAD_PREFIX)) {
            throw new VerificationException("the asset is not hosted on the official release");
        }
        if (asset.state != null && !"uploaded".equals(asset.state)) throw new VerificationException("the asset is not fully uploaded");
        if (asset.size > MAX_JAR_BYTES) throw new TrustedFetch.TooLargeException(MAX_JAR_BYTES);

        Path target = updatesDir.resolve(release.jarName());
        if (Files.isRegularFile(target) && verifiesQuietly(target, asset, release.version, descriptor)) {
            return new Result(Outcome.ALREADY_PRESENT, target);
        }

        UpdateHttp.Response response = TrustedFetch.get(http, asset.downloadUrl, "application/octet-stream", MAX_JAR_BYTES);
        if (response.status != 200) throw new IOException("the download answered HTTP " + response.status);
        byte[] bytes = response.body;
        checkBytes(bytes, asset);

        Files.createDirectories(updatesDir);
        Path part = updatesDir.resolve(release.jarName() + ".part");
        try {
            Files.write(part, bytes);
            verifyJar(part, release.version, descriptor);
            move(part, target);
        } finally {
            Files.deleteIfExists(part);
        }
        return new Result(Outcome.DOWNLOADED, target);
    }

    static void checkBytes(byte[] bytes, ReleaseInfo.Asset asset) throws IOException {
        if (bytes.length == 0) throw new VerificationException("the download is empty");
        if (bytes.length > MAX_JAR_BYTES) throw new TrustedFetch.TooLargeException(MAX_JAR_BYTES);
        if (asset.size >= 0 && bytes.length != asset.size) throw new VerificationException("the download size does not match the release");
        checkDigest(bytes, asset.digest);
    }

    public static void checkDigest(byte[] bytes, String digest) throws IOException {
        if (digest == null || digest.isEmpty()) throw new VerificationException("the release has no SHA-256 for the jar");
        if (!digest.regionMatches(true, 0, "sha256:", 0, 7)) throw new VerificationException("unsupported digest " + digest);
        String expected = digest.substring(7).toLowerCase(Locale.ROOT);
        if (!expected.matches("[0-9a-f]{64}")) throw new VerificationException("malformed digest");
        String actual = sha256(bytes);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), actual.getBytes(StandardCharsets.US_ASCII))) {
            throw new VerificationException("SHA-256 mismatch");
        }
    }

    public static String sha256(byte[] bytes) throws IOException {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder out = new StringBuilder(hash.length * 2);
            for (byte b : hash) out.append(String.format("%02x", b & 0xff));
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is not available");
        }
    }

    public static void verifyJar(Path file, Versions.Version expected, PluginDescriptor descriptor) throws IOException {
        String name = descriptor.file();
        String text;
        try (ZipFile zip = new ZipFile(file.toFile())) {
            if (zip.size() > MAX_ENTRIES) throw new VerificationException("the jar has too many entries");
            ZipEntry entry = zip.getEntry(name);
            if (entry == null || entry.isDirectory()) throw new VerificationException("the jar has no " + name);
            try (InputStream in = zip.getInputStream(entry)) {
                text = new String(readCapped(in, MAX_DESCRIPTOR_BYTES, name), StandardCharsets.UTF_8);
            }
        } catch (ZipException e) {
            throw new VerificationException("the download is not a valid jar");
        }
        checkEntries(file);

        PluginDescriptor.Fields fields;
        try {
            fields = descriptor.read(text);
        } catch (Exception e) {
            throw new VerificationException("the jar has an unreadable " + name);
        }
        if (fields == null) throw new VerificationException("the jar has an unreadable " + name);
        if (!PLUGIN_NAME.equals(fields.name)) throw new VerificationException("the jar is not the quickshop plugin");
        Versions.Version version = Versions.parse(fields.version);
        if (version == null || version.compareTo(expected) != 0) {
            throw new VerificationException("the jar version does not match release " + expected.text());
        }
        // The main class is read from the descriptor, so renaming it in a later release does not break this check.
        String main = fields.main;
        if (main == null || !CLASS_NAME.matcher(main).matches() || !hasEntry(file, main.replace('.', '/') + ".class")) {
            throw new VerificationException("the jar has no quickshop main class");
        }
    }

    private static boolean hasEntry(Path file, String name) throws IOException {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry entry = zip.getEntry(name);
            return entry != null && !entry.isDirectory();
        } catch (ZipException e) {
            throw new VerificationException("the download is not a valid jar");
        }
    }

    private static void checkEntries(Path file) throws IOException {
        long unpacked = 0;
        int entries = 0;
        byte[] buffer = new byte[8192];
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(file))) {
            while (in.getNextEntry() != null) {
                if (++entries > MAX_ENTRIES) throw new VerificationException("the jar has too many entries");
                int read;
                while ((read = in.read(buffer)) != -1) {
                    unpacked += read;
                    if (unpacked > MAX_UNPACKED_BYTES) throw new VerificationException("the jar unpacks too large");
                }
            }
        } catch (ZipException e) {
            throw new VerificationException("the jar is corrupt");
        }
        if (entries == 0) throw new VerificationException("the download is not a valid jar");
    }

    private static boolean verifiesQuietly(Path file, ReleaseInfo.Asset asset, Versions.Version version, PluginDescriptor descriptor) {
        try {
            if (Files.size(file) > MAX_JAR_BYTES) return false;
            checkBytes(Files.readAllBytes(file), asset);
            verifyJar(file, version, descriptor);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static void move(Path part, Path target) throws IOException {
        try {
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static byte[] readCapped(InputStream in, int maxBytes, String name) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) throw new VerificationException(name + " is too large");
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}

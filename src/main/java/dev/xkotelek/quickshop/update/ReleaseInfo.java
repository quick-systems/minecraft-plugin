package dev.xkotelek.quickshop.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.xkotelek.quickshop.delivery.Json;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ReleaseInfo {
    public static final String REPOSITORY = "quick-systems/minecraft-plugin";
    public static final String LATEST_URL = "https://api.github.com/repos/" + REPOSITORY + "/releases/latest";
    public static final String RELEASES_PAGE = "https://github.com/" + REPOSITORY + "/releases";
    public static final String DOWNLOAD_PREFIX = RELEASES_PAGE + "/download/";

    public final String tag;
    public final Versions.Version version;
    public final String htmlUrl;
    public final boolean draft;
    public final boolean preRelease;
    public final List<Asset> assets;

    public static final class Asset {
        public final String name;
        public final String downloadUrl;
        public final long size;
        public final String digest;
        public final String state;

        public Asset(String name, String downloadUrl, long size, String digest, String state) {
            this.name = name;
            this.downloadUrl = downloadUrl;
            this.size = size;
            this.digest = digest;
            this.state = state;
        }
    }

    private ReleaseInfo(String tag, Versions.Version version, String htmlUrl, boolean draft, boolean preRelease, List<Asset> assets) {
        this.tag = tag;
        this.version = version;
        this.htmlUrl = htmlUrl;
        this.draft = draft;
        this.preRelease = preRelease;
        this.assets = assets;
    }

    public static ReleaseInfo parse(String body) {
        JsonObject release = Json.parseObject(body);
        if (release == null) return null;
        String tag = Json.string(release, "tag_name", null);
        Versions.Version version = Versions.parse(tag);
        if (version == null) return null;
        String html = Json.string(release, "html_url", null);
        if (html == null || !html.startsWith(RELEASES_PAGE + "/")) html = RELEASES_PAGE + "/tag/v" + version.text();
        List<Asset> assets = new ArrayList<>();
        JsonElement list = release.get("assets");
        if (list != null && list.isJsonArray()) {
            JsonArray array = list.getAsJsonArray();
            for (JsonElement element : array) {
                if (!element.isJsonObject()) continue;
                JsonObject asset = element.getAsJsonObject();
                long size;
                try {
                    size = Long.parseLong(Json.string(asset, "size", "-1"));
                } catch (NumberFormatException e) {
                    size = -1;
                }
                assets.add(new Asset(
                        Json.string(asset, "name", null),
                        Json.string(asset, "browser_download_url", null),
                        size,
                        Json.string(asset, "digest", null),
                        Json.string(asset, "state", null)));
            }
        }
        return new ReleaseInfo(tag, version, html,
                Json.isTrue(release, "draft"),
                Json.isTrue(release, "prerelease"),
                Collections.unmodifiableList(assets));
    }

    public boolean official() {
        return !draft && !preRelease;
    }

    public String jarName() {
        return "quickshop-" + version.text() + ".jar";
    }

    public Asset jarAsset() {
        String expected = jarName();
        for (Asset asset : assets) {
            if (expected.equals(asset.name)) return asset;
        }
        return null;
    }
}

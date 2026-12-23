package dev.xkotelek.quickshop.delivery;

// Optional heartbeat figures sent with the order poll: online players, the player limit, the
// server software and the plugin version. A value that could not be read is null and is left
// out of the query, and quickshop versions that do not know these parameters ignore them.
public final class ServerStats {
    public static final int MAX_COUNT = 100000;
    public static final int PLATFORM_MAX_LENGTH = 40;
    public static final int VERSION_MAX_LENGTH = 32;

    public final Integer players;
    public final Integer maxPlayers;
    public final String platform;
    public final String version;

    public ServerStats(Integer players, Integer maxPlayers, String platform, String version) {
        this.players = count(players);
        this.maxPlayers = count(maxPlayers);
        this.platform = platform(platform);
        this.version = version(version);
    }

    // The query parameters for the poll URL, each starting with '&', or "" when nothing is known.
    public String query() {
        StringBuilder query = new StringBuilder();
        if (players != null) query.append("&players=").append(players);
        if (maxPlayers != null) query.append("&max_players=").append(maxPlayers);
        if (platform != null) query.append("&platform=").append(Http.encode(platform));
        if (version != null) query.append("&version=").append(Http.encode(version));
        return query.toString();
    }

    static Integer count(Integer value) {
        if (value == null || value < 0) return null;
        return Math.min(value, MAX_COUNT);
    }

    // Server software and its version, such as "Paper 1.21.4" from "Paper" and "1.21.4-R0.1-SNAPSHOT",
    // or "Velocity 3.4.0" from "Velocity" and "3.4.0-SNAPSHOT (git-1a2b3c4d-b450)".
    public static String describe(String name, String version) {
        String software = name == null ? "" : name.trim();
        String release = version == null ? "" : version.trim();
        int cut = release.length();
        for (int i = 0; i < release.length(); i++) {
            char c = release.charAt(i);
            if (c == '-' || c == ' ' || c == '(') {
                cut = i;
                break;
            }
        }
        release = release.substring(0, cut);
        if (software.isEmpty()) return release.isEmpty() ? null : release;
        return release.isEmpty() ? software : software + " " + release;
    }

    // Matches ^[A-Za-z0-9][A-Za-z0-9 ._()+/-]{0,39}$ or is null.
    public static String platform(String raw) {
        return clean(raw, " ._()+/-", PLATFORM_MAX_LENGTH);
    }

    // Matches ^[A-Za-z0-9][A-Za-z0-9._+-]{0,31}$ or is null.
    public static String version(String raw) {
        return clean(raw, "._+-", VERSION_MAX_LENGTH);
    }

    private static String clean(String raw, String allowed, int maxLength) {
        if (raw == null) return null;
        StringBuilder out = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < raw.length() && out.length() < maxLength; i++) {
            char c = raw.charAt(i);
            if (Character.isWhitespace(c)) c = ' ';
            boolean alnum = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (out.length() == 0 && !alnum) continue;
            if (!alnum && allowed.indexOf(c) < 0) continue;
            if (c == ' ') {
                if (space) continue;
                space = true;
            } else {
                space = false;
            }
            out.append(c);
        }
        int end = out.length();
        while (end > 0 && out.charAt(end - 1) == ' ') end--;
        return end == 0 ? null : out.substring(0, end);
    }
}

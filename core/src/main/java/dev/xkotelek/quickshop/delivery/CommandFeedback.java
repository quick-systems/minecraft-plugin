package dev.xkotelek.quickshop.delivery;

// Tells a failed command from a working one by its feedback. Vanilla commands always "succeed" for Bukkit's
// dispatchCommand, so the feedback is the only place their failure shows.
public final class CommandFeedback {
    // Adventure's NamedTextColor.RED. Vanilla's sendFailure wraps every failure message in this color, and
    // nothing in a successful message has it at the top level.
    public static final int RED = 0xFF5555;

    // Console lines of vanilla failures, as Spigot 1.21.1 logs them for the console. Only lines that can never
    // come from a working command are listed; anything else counts as a success.
    private static final String HERE = "<--[HERE]";
    private static final String[] STARTS = {
            "Unknown or incomplete command",
            "Incorrect argument for command",
            "No player was found",
            "No entity was found",
            "That player does not exist",
            "Can't give more than ",
    };

    private CommandFeedback() {
    }

    public static boolean failureLine(String line) {
        if (line == null) return false;
        String text = line.trim();
        if (text.isEmpty()) return false;
        if (text.endsWith(HERE)) return true;
        for (String start : STARTS) {
            if (text.startsWith(start)) return true;
        }
        return false;
    }

    public static boolean failureColor(Integer rgb) {
        return rgb != null && rgb == RED;
    }
}

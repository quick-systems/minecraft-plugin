package dev.xkotelek.quickshop.delivery;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

// Decides which sender runs a delivery command on Paper and Folia. The feedback sender (Server#createCommandSender)
// reads a vanilla command's failure, but it is not a ConsoleCommandSender, and many plugin commands refuse or act
// differently for anything but the console. So only a command the server's command map knows and that no plugin
// owns runs with it; a plugin command, an unknown command, and anything unsure keep the console as before.
public final class CommandRouting {
    public enum Owner { PLUGIN, SERVER, UNKNOWN }

    // Vanilla commands that run other commands, which may belong to a plugin and would then see the feedback sender.
    private static final Set<String> RUNS_OTHERS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("execute", "function", "return")));

    private CommandRouting() {
    }

    // The label the command map is asked about: no leading "/", the first word, lower case, any "namespace:" kept.
    public static String label(String command) {
        if (command == null) return "";
        String text = command.trim();
        while (text.startsWith("/")) text = text.substring(1);
        int space = 0;
        while (space < text.length() && !Character.isWhitespace(text.charAt(space))) space++;
        return text.substring(0, space).toLowerCase(Locale.ROOT);
    }

    public static boolean feedbackSender(boolean available, String label, Owner owner) {
        if (!available || label == null || label.isEmpty() || owner != Owner.SERVER) return false;
        String bare = label.substring(label.indexOf(':') + 1);
        return !bare.isEmpty() && !RUNS_OTHERS.contains(bare);
    }
}

package dev.xkotelek.quickshop.util;

import dev.xkotelek.quickshop.delivery.CommandFeedback;
import dev.xkotelek.quickshop.delivery.CommandRouting;
import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Logger;

// Runs delivery commands on the main thread (Folia: the global region) and tells whether they failed.
// Bukkit's dispatchCommand returns true for every vanilla command, even one that fails, so the feedback decides:
// - Paper and Folia: a sender from Server#createCommandSender gets the feedback as components. It has the
//   console's permissions, and its feedback is never broadcast to operators in chat. A failure is red at the top.
//   It is not a ConsoleCommandSender, so it only runs commands the command map knows and no plugin owns
//   (CommandRouting); plugin commands and anything unsure run on the console as below.
// - Spigot and older Paper: the console runs it, sendCommandFeedback is off in every world while it runs (so
//   operators get no "[Server: ...]" lines) and the console lines it logs are checked for vanilla failures.
// Every feedback line still reaches the server log, so the owner can see what a command did.
final class CommandRunner {
    static final String UNKNOWN = "failed or is unknown";

    private final Logger log;
    private final Method createSender;
    private final Method color;
    private final Method value;
    private final Object plain;
    private final Method serialize;
    private final ConsoleCapture capture;
    private final Method commandMap;
    private final boolean folia;

    CommandRunner(Logger log) {
        this.log = log;
        Method sender = null;
        Method color = null;
        Method value = null;
        Object plain = null;
        Method serialize = null;
        try {
            sender = Server.class.getMethod("createCommandSender", Consumer.class);
            ClassLoader loader = Bukkit.getServer().getClass().getClassLoader();
            Class<?> component = Class.forName("net.kyori.adventure.text.Component", true, loader);
            color = component.getMethod("color");
            value = Class.forName("net.kyori.adventure.text.format.TextColor", true, loader).getMethod("value");
            try {
                Class<?> serializer = Class.forName("net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer", true, loader);
                plain = serializer.getMethod("plainText").invoke(null);
                serialize = serializer.getMethod("serialize", component);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                plain = null;
                serialize = null;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            sender = null;
        }
        this.createSender = sender;
        this.color = color;
        this.value = value;
        this.plain = plain;
        this.serialize = serialize;
        // The console path also runs on Paper and Folia now (plugin commands), so the log is read there too.
        this.capture = ConsoleCapture.install(Bukkit.getServer().getClass().getClassLoader());
        Method map = null;
        if (sender != null) {
            try {
                map = Bukkit.getServer().getClass().getMethod("getCommandMap");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                map = null;
            }
        }
        this.commandMap = map;
        boolean regions;
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            regions = true;
        } catch (ClassNotFoundException | LinkageError e) {
            regions = false;
        }
        this.folia = regions;
    }

    String mode() {
        String console = capture != null ? "the console with its log checked" : "the console without its log";
        if (createSender != null && commandMap != null) return "a feedback sender for server commands and " + console + " for plugin commands";
        return console;
    }

    void close() {
        if (capture != null) capture.uninstall();
    }

    // null when the command worked, otherwise a short reason.
    String run(String command) {
        String label = CommandRouting.label(command);
        if (createSender != null && CommandRouting.feedbackSender(commandMap != null, label, owner(label))) {
            List<Object> feedback = new ArrayList<>();
            CommandSender sender = feedbackSender(feedback);
            if (sender != null) return runForwarded(sender, feedback, command);
        }
        return runOnConsole(command);
    }

    // Who owns the command the label names. UNKNOWN when the map cannot be read or does not know it.
    private CommandRouting.Owner owner(String label) {
        if (commandMap == null || label.isEmpty()) return CommandRouting.Owner.UNKNOWN;
        try {
            Object map = commandMap.invoke(Bukkit.getServer());
            Command found = map instanceof CommandMap ? ((CommandMap) map).getCommand(label) : null;
            if (found == null) return CommandRouting.Owner.UNKNOWN;
            return found instanceof PluginIdentifiableCommand ? CommandRouting.Owner.PLUGIN : CommandRouting.Owner.SERVER;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return CommandRouting.Owner.UNKNOWN;
        }
    }

    private CommandSender feedbackSender(List<Object> feedback) {
        try {
            Consumer<Object> collect = feedback::add;
            Object sender = createSender.invoke(Bukkit.getServer(), collect);
            return sender instanceof CommandSender ? (CommandSender) sender : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            log.fine("Could not create a feedback sender, the console runs the command: " + e);
            return null;
        }
    }

    private String runForwarded(CommandSender sender, List<Object> feedback, String command) {
        boolean known = Bukkit.dispatchCommand(sender, command);
        String failure = null;
        for (Object component : feedback) {
            String text = text(component);
            if (CommandFeedback.failureColor(rgb(component))) {
                log.warning("[" + command + "] " + text);
                if (failure == null) failure = text;
            } else {
                log.info("[" + command + "] " + text);
            }
        }
        if (!known) return UNKNOWN;
        return failure == null ? null : failed(failure);
    }

    private String runOnConsole(String command) {
        Map<World, Boolean> silenced = new LinkedHashMap<>();
        List<String> lines;
        boolean known;
        try {
            // Folia ticks regions in parallel, so a world rule is never flipped there; its vanilla commands use the
            // feedback sender, which never informs operators anyway.
            if (!folia) silence(silenced);
            if (capture != null) capture.begin();
            try {
                known = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
            } finally {
                lines = capture == null ? new ArrayList<String>() : capture.end();
            }
        } finally {
            restore(silenced);
        }
        if (!known) return UNKNOWN;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (!CommandFeedback.failureLine(line)) continue;
            // The "...command<--[HERE]" line follows the message that says what is wrong.
            if (line.trim().endsWith("<--[HERE]") && i > 0 && !CommandFeedback.failureLine(lines.get(i - 1))) {
                return failed(lines.get(i - 1).trim() + " " + line.trim());
            }
            return failed(line.trim());
        }
        return null;
    }

    private static String failed(String feedback) {
        return "failed with \"" + feedback + "\"";
    }

    // Operators get "[Server: ...]" for console commands while sendCommandFeedback is on, so it is off in every
    // world for the length of the command and comes back right after, even when the command throws.
    private void silence(Map<World, Boolean> silenced) {
        try {
            for (World world : Bukkit.getWorlds()) {
                if (Boolean.TRUE.equals(world.getGameRuleValue(GameRule.SEND_COMMAND_FEEDBACK))) {
                    silenced.put(world, Boolean.TRUE);
                    world.setGameRule(GameRule.SEND_COMMAND_FEEDBACK, false);
                }
            }
        } catch (RuntimeException | LinkageError e) {
            log.fine("Could not turn off command feedback for a delivery command: " + e);
        }
    }

    private void restore(Map<World, Boolean> silenced) {
        for (Map.Entry<World, Boolean> entry : silenced.entrySet()) {
            try {
                World world = entry.getKey();
                // Only a rule that is still off is turned back on, so a command that turned it on itself is kept.
                if (Boolean.FALSE.equals(world.getGameRuleValue(GameRule.SEND_COMMAND_FEEDBACK))) {
                    world.setGameRule(GameRule.SEND_COMMAND_FEEDBACK, entry.getValue());
                }
            } catch (RuntimeException | LinkageError e) {
                log.warning("Could not turn sendCommandFeedback back on in world " + entry.getKey().getName() + ", set it again with /gamerule: " + e);
            }
        }
    }

    private Integer rgb(Object component) {
        try {
            Object textColor = color.invoke(component);
            return textColor == null ? null : (Integer) value.invoke(textColor);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private String text(Object component) {
        if (plain != null) {
            try {
                return String.valueOf(serialize.invoke(plain, component));
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        return String.valueOf(component);
    }
}

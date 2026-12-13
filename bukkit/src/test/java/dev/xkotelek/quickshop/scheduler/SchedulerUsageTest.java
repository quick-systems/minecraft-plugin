package dev.xkotelek.quickshop.scheduler;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Folia throws on every Bukkit scheduler call, so only the Bukkit implementation may make them.
class SchedulerUsageTest {
    @Test
    void onlyTheBukkitTaskSchedulerTouchesTheBukkitScheduler() throws IOException {
        List<Path> sources;
        try (Stream<Path> files = Files.walk(Paths.get("src/main/java"))) {
            sources = files.filter(path -> path.toString().endsWith(".java")).collect(Collectors.toList());
        }
        assertTrue(sources.size() > 5);
        for (Path source : sources) {
            if (source.endsWith(Paths.get("scheduler", "BukkitTaskScheduler.java"))) continue;
            String code = new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
            for (String forbidden : new String[]{"getScheduler\\(\\)", "\\bBukkitScheduler\\b", "\\bBukkitRunnable\\b", "\\bBukkitTask\\b", "\\brunTask", "\\bcancelTasks\\b"}) {
                assertFalse(Pattern.compile(forbidden).matcher(code).find(), source + " matches " + forbidden);
            }
        }
    }
}

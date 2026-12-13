package dev.xkotelek.quickshop.velocity;

import dev.xkotelek.quickshop.update.PluginDescriptor;
import dev.xkotelek.quickshop.update.UpdateSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityConfigTest {
    @TempDir
    Path dataDirectory;

    @Test
    void theBundledConfigHasEveryKeyWithTheServerDefaults() {
        VelocityConfig config = VelocityConfig.defaults();
        assertTrue(config.problems.isEmpty(), config.problems.toString());
        assertFalse(config.debug);
        assertEquals("", config.shopId);
        assertEquals("", config.apiKey);
        assertEquals("", config.serverInternalIp);
        assertEquals(5, config.checkIntervalSeconds);
        assertTrue(config.deliverToOfflinePlayers);
        assertTrue(config.broadcastBoughtMessage);
        assertEquals(VelocityConfig.DEFAULT_BOUGHT_MESSAGE, config.boughtMessage);
        assertTrue(config.updateCheck.enabled());
        assertEquals(UpdateSettings.DEFAULT_INTERVAL_HOURS, config.updateCheck.intervalHours());
        assertFalse(config.updateCheck.download());
        assertFalse(config.configured());
    }

    @Test
    void theFirstStartWritesTheTemplateAndLaterStartsKeepTheFile() throws Exception {
        VelocityConfig.load(dataDirectory);
        Path file = dataDirectory.resolve("config.yml");
        assertEquals(VelocityConfig.template(), new String(Files.readAllBytes(file), StandardCharsets.UTF_8));

        String edited = VelocityConfig.template().replace("shopId: ''", "shopId: 'shop_1'").replace("apiKey: ''", "apiKey: 'key'");
        Files.write(file, edited.getBytes(StandardCharsets.UTF_8));
        VelocityConfig config = VelocityConfig.load(dataDirectory);
        assertTrue(config.configured());
        assertEquals("shop_1", config.shopId);
        assertEquals(edited, new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
    }

    @Test
    void missingAndMistypedKeysUseTheDefaultsAndAreReported() {
        VelocityConfig config = VelocityConfig.parse("shopId: 12\napiKey: 'key'\ncheckIntervalSeconds: 'often'\ndebug: 'yes'\n"
                + "serverInternalIp: ' 10.0.0.5:25577 '\nboughtMessage: [ '&aHi %player%', 3, true ]\nupdate-check:\n  interval-hours: -2\n");
        assertEquals("", config.shopId);
        assertEquals("key", config.apiKey);
        assertEquals("10.0.0.5:25577", config.serverInternalIp);
        assertEquals(5, config.checkIntervalSeconds);
        assertFalse(config.debug);
        assertEquals(List.of("&aHi %player%", "3", "true"), config.boughtMessage);
        assertEquals(UpdateSettings.DEFAULT_INTERVAL_HOURS, config.updateCheck.intervalHours());
        String problems = String.join(", ", config.problems);
        for (String key : new String[]{"shopId", "checkIntervalSeconds", "debug", "deliverToOfflinePlayers", "broadcastBoughtMessage",
                "update-check.enabled", "update-check.interval-hours", "update-check.download"}) {
            assertTrue(problems.contains(key), key + " missing from " + problems);
        }
        assertFalse(problems.contains("apiKey"));
        assertFalse(problems.contains("boughtMessage"));
    }

    @Test
    void anEmptyMessageListSendsNothing() {
        assertEquals(List.of(), VelocityConfig.parse("boughtMessage: []\n").boughtMessage);
    }

    @Test
    void brokenYamlFallsBackToTheDefaults() {
        VelocityConfig config = VelocityConfig.parse("shopId: [unclosed\n");
        assertEquals("", config.shopId);
        assertTrue(config.problems.get(0).contains("not valid YAML"), config.problems.toString());
        assertTrue(VelocityConfig.parse("just a string").problems.get(0).contains("whole file"));
        assertEquals(VelocityConfig.DEFAULT_BOUGHT_MESSAGE, VelocityConfig.parse("").boughtMessage);
    }

    @Test
    void velocityPluginJsonNamesThisPluginItsVersionAndItsMainClass() throws Exception {
        String json;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("velocity-plugin.json")) {
            assertNotNull(in);
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        PluginDescriptor.Fields fields = PluginDescriptor.VELOCITY.read(json);
        assertEquals("quickshop", fields.name);
        assertFalse(fields.version.contains("$"), fields.version);
        assertEquals(QuickshopVelocity.class.getName(), fields.main);
    }
}

package dev.xkotelek.quickshop.delivery;

import org.junit.jupiter.api.Test;

import static dev.xkotelek.quickshop.delivery.CommandRouting.Owner.PLUGIN;
import static dev.xkotelek.quickshop.delivery.CommandRouting.Owner.SERVER;
import static dev.xkotelek.quickshop.delivery.CommandRouting.Owner.UNKNOWN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandRoutingTest {
    @Test
    void theLabelIsTheFirstWordWithoutASlashInLowerCase() {
        assertEquals("give", CommandRouting.label("give Steve diamond 2.00"));
        assertEquals("give", CommandRouting.label("  /Give Steve diamond"));
        assertEquals("minecraft:give", CommandRouting.label("/minecraft:give Steve diamond"));
        assertEquals("luckperms:lp", CommandRouting.label("luckperms:lp user Steve parent add vip"));
        assertEquals("say", CommandRouting.label("say"));
        assertEquals("", CommandRouting.label("   "));
        assertEquals("", CommandRouting.label(null));
    }

    @Test
    void onlyACommandOfTheServerThatNoPluginOwnsGetsTheFeedbackSender() {
        assertTrue(CommandRouting.feedbackSender(true, "give", SERVER));
        assertTrue(CommandRouting.feedbackSender(true, "minecraft:give", SERVER));
        assertTrue(CommandRouting.feedbackSender(true, "title", SERVER));
        assertFalse(CommandRouting.feedbackSender(true, "lp", PLUGIN), "a plugin command keeps the console");
        assertFalse(CommandRouting.feedbackSender(true, "luckperms:lp", PLUGIN));
        assertFalse(CommandRouting.feedbackSender(true, "crate", UNKNOWN), "not in the command map: the console, as before");
        assertFalse(CommandRouting.feedbackSender(false, "give", SERVER), "no feedback sender on this server");
        assertFalse(CommandRouting.feedbackSender(true, "", SERVER));
        assertFalse(CommandRouting.feedbackSender(true, null, SERVER));
        assertFalse(CommandRouting.feedbackSender(true, "minecraft:", SERVER));
    }

    @Test
    void vanillaCommandsThatRunOtherCommandsKeepTheConsole() {
        assertFalse(CommandRouting.feedbackSender(true, "execute", SERVER));
        assertFalse(CommandRouting.feedbackSender(true, "minecraft:execute", SERVER));
        assertFalse(CommandRouting.feedbackSender(true, "function", SERVER));
        assertFalse(CommandRouting.feedbackSender(true, "return", SERVER));
    }
}

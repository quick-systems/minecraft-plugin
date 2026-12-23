package dev.xkotelek.quickshop.delivery;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandFeedbackTest {
    // Lines as Spigot 1.21.1 logged them for console commands on a test server.
    @Test
    void vanillaFailuresFromTheConsoleAreFailures() {
        assertTrue(CommandFeedback.failureLine("...e diamond 2.00<--[HERE]"));
        assertTrue(CommandFeedback.failureLine("...ive Steve minecraft:nonexistent 1<--[HERE]"));
        assertTrue(CommandFeedback.failureLine("No player was found"));
        assertTrue(CommandFeedback.failureLine("No entity was found"));
        assertTrue(CommandFeedback.failureLine("Unknown or incomplete command, see below for error"));
        assertTrue(CommandFeedback.failureLine("Incorrect argument for command"));
        assertTrue(CommandFeedback.failureLine("Can't give more than 6400 of [Diamond]"));
    }

    @Test
    void successesAndOtherLinesAreNotFailures() {
        assertFalse(CommandFeedback.failureLine("Gave 2 [Diamond] to Steve"));
        assertFalse(CommandFeedback.failureLine("Set the time to 1000"));
        assertFalse(CommandFeedback.failureLine("[Not Secure] [Server] hello"));
        assertFalse(CommandFeedback.failureLine("[SomePlugin] No player was found"));
        assertFalse(CommandFeedback.failureLine("Invalid integer '2.00'"));
        assertFalse(CommandFeedback.failureLine(""));
        assertFalse(CommandFeedback.failureLine(null));
    }

    @Test
    void onlyVanillaFailureRedIsAFailure() {
        assertTrue(CommandFeedback.failureColor(0xFF5555));
        assertFalse(CommandFeedback.failureColor(0xAA0000));
        assertFalse(CommandFeedback.failureColor(0xFFFFFF));
        assertFalse(CommandFeedback.failureColor(null));
    }
}

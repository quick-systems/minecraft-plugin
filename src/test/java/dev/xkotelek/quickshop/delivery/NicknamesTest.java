package dev.xkotelek.quickshop.delivery;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NicknamesTest {
    @Test
    void acceptsTheQuickshopRule() {
        for (String nickname : new String[]{"Steve", "abc", "Steve_1", "A234567890123456", "___"}) {
            assertTrue(Nicknames.isValid(nickname), nickname);
        }
    }

    @Test
    void rejectsAnythingThatCouldChangeACommand() {
        String[] bad = {null, "", "ab", "A2345678901234567", "unknown player", "@a", "@p[r=5]", "x 64", "Steve;op", "Steve\n", " Steve", "Ste-ve", "Stéve", "%player%", "{player}"};
        for (String nickname : bad) {
            assertFalse(Nicknames.isValid(nickname), String.valueOf(nickname));
        }
    }

    @Test
    void substitutionRefusesAnInvalidNickname() {
        assertThrows(IllegalArgumentException.class, () -> OrderCommands.substitute("give {player} diamond", "unknown player"));
        assertThrows(IllegalArgumentException.class, () -> OrderCommands.substitute("give {player} diamond", ""));
    }
}

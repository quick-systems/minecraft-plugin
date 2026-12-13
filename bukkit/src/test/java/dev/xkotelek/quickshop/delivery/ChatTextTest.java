package dev.xkotelek.quickshop.delivery;

import org.bukkit.ChatColor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChatTextTest {
    @Test
    void theTemplateKeepsItsColoursButInsertedValuesCannotAddAny() {
        String template = ChatColor.translateAlternateColorCodes('&', "&lPLAYER &d&l%player%&r&l BOUGHT &d%item%");
        String out = ChatText.render(template, "Steve", "§kVIP&c§4 Rank§");
        assertEquals("§lPLAYER §d§lSteve§r§l BOUGHT §dVIP&c Rank", out);
    }

    @Test
    void colorizeMatchesBukkit() {
        String[] samples = {"&lPLAYER &d&l%player%&r&l BOUGHT", "&x&a&B&c1 &z && &", "", "no codes", "&&a&A"};
        for (String sample : samples) {
            assertEquals(ChatColor.translateAlternateColorCodes('&', sample), ChatText.colorize(sample), sample);
        }
    }

    @Test
    void stripRemovesControlCharacters() {
        assertEquals("ab", ChatText.strip("a\n\u0000b"));
        assertEquals("", ChatText.strip(null));
    }
}

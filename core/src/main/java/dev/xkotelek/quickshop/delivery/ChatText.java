package dev.xkotelek.quickshop.delivery;

public final class ChatText {
    private static final char SECTION = '§';
    private static final String CODES = "0123456789AaBbCcDdEeFfKkLlMmNnOoRrXx";

    private ChatText() {
    }

    public static String strip(String value) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == SECTION) {
                i++;
                continue;
            }
            if (Character.isISOControl(c)) continue;
            out.append(c);
        }
        return out.toString();
    }

    // The same as Bukkit's ChatColor.translateAlternateColorCodes('&', text), for platforms without it.
    public static String colorize(String text) {
        if (text == null) return "";
        char[] chars = text.toCharArray();
        for (int i = 0; i < chars.length - 1; i++) {
            if (chars[i] == '&' && CODES.indexOf(chars[i + 1]) > -1) {
                chars[i] = SECTION;
                chars[i + 1] = Character.toLowerCase(chars[i + 1]);
            }
        }
        return new String(chars);
    }

    public static String render(String translatedTemplate, String player, String item) {
        if (translatedTemplate == null || translatedTemplate.isEmpty()) return "";
        return translatedTemplate
                .replace("%player%", strip(player))
                .replace("%item%", strip(item));
    }
}

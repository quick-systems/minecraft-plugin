package dev.xkotelek.quickshop.delivery;

public final class ChatText {
    private static final char SECTION = '§';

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

    public static String render(String translatedTemplate, String player, String item) {
        if (translatedTemplate == null || translatedTemplate.isEmpty()) return "";
        return translatedTemplate
                .replace("%player%", strip(player))
                .replace("%item%", strip(item));
    }
}

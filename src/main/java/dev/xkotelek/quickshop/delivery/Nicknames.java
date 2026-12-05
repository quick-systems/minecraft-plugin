package dev.xkotelek.quickshop.delivery;

import java.util.regex.Pattern;

public final class Nicknames {
    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9_]{3,16}$");

    private Nicknames() {
    }

    public static boolean isValid(String nickname) {
        return nickname != null && VALID.matcher(nickname).matches();
    }
}

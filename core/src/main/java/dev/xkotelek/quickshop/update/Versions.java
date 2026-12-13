package dev.xkotelek.quickshop.update;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Versions {
    private static final Pattern FORMAT = Pattern.compile(
            "[vV]?(\\d{1,9}(?:\\.\\d{1,9}){0,5})(?:-([0-9A-Za-z]+(?:\\.[0-9A-Za-z]+)*))?(?:\\+[0-9A-Za-z.-]+)?");

    private Versions() {
    }

    public static final class Version implements Comparable<Version> {
        private final List<Integer> numbers;
        private final List<String> preRelease;
        private final String text;

        private Version(List<Integer> numbers, List<String> preRelease, String text) {
            this.numbers = numbers;
            this.preRelease = preRelease;
            this.text = text;
        }

        public boolean isPreRelease() {
            return !preRelease.isEmpty();
        }

        public String text() {
            return text;
        }

        @Override
        public int compareTo(Version other) {
            int length = Math.max(numbers.size(), other.numbers.size());
            for (int i = 0; i < length; i++) {
                int mine = i < numbers.size() ? numbers.get(i) : 0;
                int theirs = i < other.numbers.size() ? other.numbers.get(i) : 0;
                if (mine != theirs) return mine < theirs ? -1 : 1;
            }
            if (preRelease.isEmpty() || other.preRelease.isEmpty()) {
                if (preRelease.isEmpty() && other.preRelease.isEmpty()) return 0;
                return preRelease.isEmpty() ? 1 : -1;
            }
            int shared = Math.min(preRelease.size(), other.preRelease.size());
            for (int i = 0; i < shared; i++) {
                int result = compareIdentifier(preRelease.get(i), other.preRelease.get(i));
                if (result != 0) return result;
            }
            return Integer.compare(preRelease.size(), other.preRelease.size());
        }

        @Override
        public String toString() {
            return text;
        }
    }

    public static Version parse(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        Matcher matcher = FORMAT.matcher(trimmed);
        if (!matcher.matches()) return null;
        List<Integer> numbers = new ArrayList<>();
        for (String part : matcher.group(1).split("\\.")) numbers.add(Integer.parseInt(part));
        List<String> preRelease = new ArrayList<>();
        if (matcher.group(2) != null) Collections.addAll(preRelease, matcher.group(2).split("\\."));
        String text = matcher.group(2) == null ? matcher.group(1) : matcher.group(1) + "-" + matcher.group(2);
        return new Version(Collections.unmodifiableList(numbers), Collections.unmodifiableList(preRelease), text);
    }

    public static int compare(String a, String b) {
        Version left = require(a);
        Version right = require(b);
        return left.compareTo(right);
    }

    public static boolean isNewer(String candidate, String installed) {
        return compare(candidate, installed) > 0;
    }

    public static boolean same(String a, String b) {
        return compare(a, b) == 0;
    }

    private static Version require(String raw) {
        Version version = parse(raw);
        if (version == null) throw new IllegalArgumentException("not a version: " + raw);
        return version;
    }

    private static int compareIdentifier(String a, String b) {
        boolean aNumeric = isNumeric(a);
        boolean bNumeric = isNumeric(b);
        if (aNumeric && bNumeric) {
            String left = stripLeadingZeros(a);
            String right = stripLeadingZeros(b);
            if (left.length() != right.length()) return left.length() < right.length() ? -1 : 1;
            return Integer.signum(left.compareTo(right));
        }
        if (aNumeric != bNumeric) return aNumeric ? -1 : 1;
        return Integer.signum(a.compareTo(b));
    }

    private static String stripLeadingZeros(String value) {
        int start = 0;
        while (start < value.length() - 1 && value.charAt(start) == '0') start++;
        return value.substring(start);
    }

    private static boolean isNumeric(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) return false;
        }
        return !value.isEmpty();
    }
}

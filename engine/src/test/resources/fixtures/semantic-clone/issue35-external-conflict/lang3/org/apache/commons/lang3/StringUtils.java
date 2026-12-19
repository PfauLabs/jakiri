package org.apache.commons.lang3;

public final class StringUtils {
    public static String abbreviate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    public static String trimToEmpty(String s) {
        return s == null ? "" : s.trim();
    }
}

package demo.util;

public final class Labels {
    private Labels() {}

    public static String format(String text) {
        return trim(text);
    }

    public static String trim(String text) {
        return text.trim();
    }

    static String shout(String text) {
        return text.toUpperCase();
    }
}

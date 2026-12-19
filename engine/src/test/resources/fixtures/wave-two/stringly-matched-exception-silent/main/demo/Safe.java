package demo;

public class Safe {
    static int parse(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            // External JDK error, no matching project throw -> silent
            if (e.getMessage() != null && e.getMessage().contains("For input string")) {
                return -1;
            }
            throw e;
        }
    }

    static void logOnly() {
        try {
            boom();
        } catch (IllegalStateException e) {
            System.err.println(e.getMessage());
        }
    }

    static void boom() {
        throw new IllegalStateException("boom");
    }

    public static void main(String[] args) {
        parse("x");
        logOnly();
    }
}

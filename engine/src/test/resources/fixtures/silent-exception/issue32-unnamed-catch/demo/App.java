package demo;

public class App {
    static void okUnnamedEmpty(String s) {
        try {
            Integer.parseInt(s);
        } catch (IllegalArgumentException _) {
        }
    }

    static String okUnnamedFallback(String s) {
        try {
            return String.valueOf(Integer.parseInt(s));
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    static void okUnnamedInterruptedRestored() {
        try {
            Thread.sleep(1);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return;
        }
    }

    static void badUnnamedInterruptedDropped() {
        try {
            Thread.sleep(1);
        } catch (InterruptedException _) {
        }
    }
}

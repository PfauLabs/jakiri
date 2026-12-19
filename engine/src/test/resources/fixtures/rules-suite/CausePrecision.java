package demo;

import java.io.IOException;

class ConfigEx extends RuntimeException {
    ConfigEx(String msg) {
        super(msg);
    }

    ConfigEx(String msg, Throwable cause) {
        super(msg, cause);
    }
}

public class CausePrecision {
    static int okNarrowTranslation(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new ConfigEx("bad number: " + s);
        }
    }

    static void badInfraErasure() {
        try {
            throw new IOException("disk");
        } catch (IOException e) {
            throw new ConfigEx("disk failed");
        }
    }

    static int badMessageCopy(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new ConfigEx("bad: " + e.getMessage());
        }
    }

    public static void main(String[] args) {
        okNarrowTranslation("1");
        badInfraErasure();
        badMessageCopy("2");
    }
}

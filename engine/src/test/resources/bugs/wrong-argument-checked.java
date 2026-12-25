package demo;

import java.util.Objects;

public final class Main {
    static void copy(String from, String to) {
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(from, "to must not be null"); // bad
        System.out.println(from + to);
    }

    static void move(String from, String to) {
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        Objects.requireNonNull(from.trim(), "to must not be null");
        System.out.println(from + to);
    }

    static void write(StringBuilder out, String name) {
        append(out, "name");
        out.append(name);
    }

    private static void append(StringBuilder out, String key) {
        out.append(key).append('=');
    }

    public static void main(String[] args) {
        copy(args[0], args[1]);
        move(args[0], args[1]);
        write(new StringBuilder(), args[0]);
    }
}

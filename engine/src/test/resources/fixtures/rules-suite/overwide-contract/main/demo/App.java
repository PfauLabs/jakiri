package demo;

import java.util.Optional;

public class App {
    static String greet(@Nullable String name) {
        return name == null ? "anon" : name;
    }

    static Optional<String> alwaysPresent(String s) {
        return Optional.of(s);
    }

    static Optional<String> maybeEmpty(String s) {
        return s.isEmpty() ? Optional.empty() : Optional.of(s);
    }

    public static void main(String[] args) {
        greet("alice");
        alwaysPresent("x");
        maybeEmpty("y");
    }
}

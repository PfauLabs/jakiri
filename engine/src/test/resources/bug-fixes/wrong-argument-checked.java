package demo;

import java.util.Objects;

public final class Main {
    static void copy(String from, String to) {
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(from, "to must not be null");
        System.out.println(from + to);
    }

    public static void main(String[] args) throws Exception {
        copy("a", "b");
    }
}
// fixed:
package demo;

import java.util.Objects;

public final class Main {
    static void copy(String from, String to) {
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        System.out.println(from + to);
    }

    public static void main(String[] args) throws Exception {
        copy("a", "b");
    }
}

package demo;

import org.slf4j.Logger;

public final class Main {
    public static void main(String[] args) {
        run(new Logger() {}, args.length, new IllegalStateException());
    }

    static void run(Logger log, int n, Exception e) {
        log.info("got {} of {}", n); // bad
        log.info("got {:.2f}", n); // bad
        log.info("got {} and {} and {}", n, n); // bad
        log.info("done", n); // bad
        log.info("got {}", n);
        log.info("got {} and {} and {}", n, n, n);
        log.info("got {}", n, e);
        log.info("failed", e);
        log.info("failed {}", e);
        log.info("the set is \\{}");
        log.info("got " + n + " {}", n);
    }

    static void handle(Logger log, java.sql.SQLException e) {
        log.info("failed", e);
    }
}
// file: org/slf4j/Logger.java
package org.slf4j;

public interface Logger {
    default void info(String message) {}
    default void info(String message, Object a) {}
    default void info(String message, Object a, Object b) {}
    default void info(String message, Object... rest) {}
    default void info(String message, Throwable e) {}
}

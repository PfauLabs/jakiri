package demo;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public final class Main {
    private final InputStream kept;

    Main(Path path) throws IOException {
        kept = Files.newInputStream(path);
    }

    static InputStream open(Path path) throws IOException {
        return new BufferedInputStream(Files.newInputStream(path));
    }

    static int first(InputStream in) throws IOException {
        return in.read();
    }

    static int firstAndClose(InputStream in) throws IOException {
        try (in) {
            return in.read();
        }
    }

    static Properties load(Path path) throws IOException {
        var properties = new Properties();
        properties.load(Files.newBufferedReader(path)); // bad
        return properties;
    }

    static void run() {
        var pool = Executors.newFixedThreadPool(2); // bad
        pool.submit(() -> System.out.println("x"));
    }

    static java.nio.channels.AsynchronousChannelGroup group() throws IOException {
        return java.nio.channels.AsynchronousChannelGroup.withThreadPool(Executors.newCachedThreadPool());
    }

    interface Work {
        void on(java.sql.Connection connection) throws java.sql.SQLException;
    }

    static void query(javax.sql.DataSource source, java.sql.Connection shared) throws java.sql.SQLException {
        Work work = c -> c.createStatement().execute("a");
        work.on(shared);
        try (var connection = source.getConnection()) {
            connection.createStatement().execute("b");
        }
        shared.createStatement().execute("c"); // bad
    }

    static void write(Path path) throws IOException {
        var out = Files.newOutputStream(path); // bad
        out.write(1);
        out.close();
    }

    static void writeWell(Path path) throws IOException {
        try (var in = Files.newInputStream(path);
                var out = new OutputStreamWriter(Files.newOutputStream(path), StandardCharsets.UTF_8)) {
            out.write(in.read());
        }
        var out = Files.newOutputStream(path);
        try {
            out.write(1);
        } finally {
            out.close();
        }
    }

    public static void main(String[] args) throws Exception {
        var path = Path.of(args[0]);
        run();
        group().shutdown();
        query(null, null);
        write(path);
        writeWell(path);
        System.out.println(load(path));
        System.out.println(use(path) + new Main(path).kept.read());
    }

    static int use(Path path) throws IOException {
        return first(open(path)) // bad
                + firstAndClose(open(path));
    }
}

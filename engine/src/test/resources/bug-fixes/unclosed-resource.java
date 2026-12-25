package demo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class Main {
    static void write(Path path) throws IOException {
        var out = Files.newOutputStream(path);
        for (var i = 0; i < 3; i++) {
            out.write(i); // one }
        }

        out.close();
    }

    static int read(Path path) throws IOException {
        if (path.isAbsolute()) {
            var in = Files.newInputStream(path);
            return in.read();
        }
        return 0;
    }

    public static void main(String[] args) throws Exception {
        write(Path.of("a"));
        System.out.println(read(Path.of("a")));
    }
}
// fixed:
package demo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class Main {
    static void write(Path path) throws IOException {
        try (var out = Files.newOutputStream(path)) {
            for (var i = 0; i < 3; i++) {
                out.write(i); // one }
            }
        }
    }

    static int read(Path path) throws IOException {
        if (path.isAbsolute()) {
            try (var in = Files.newInputStream(path)) {
                return in.read();
            }
        }
        return 0;
    }

    public static void main(String[] args) throws Exception {
        write(Path.of("a"));
        System.out.println(read(Path.of("a")));
    }
}

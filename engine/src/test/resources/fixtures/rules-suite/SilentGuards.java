package demo;

import java.io.Closeable;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

public class SilentGuards {
    static void observeError(Throwable t) {
        System.err.println(t);
    }

    static String withObserver(Path p) {
        try {
            return Files.readString(p);
        } catch (Exception e) {
            observeError(e);
            return null;
        }
    }

    static String optionalFile(Path p) throws Exception {
        try {
            return Files.readString(p);
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    static void safeClose(Closeable c) {
        try {
            c.close();
        } catch (Exception e) {
            System.err.println(e);
        }
    }

    public static void main(String[] args) throws Exception {
        withObserver(Path.of("a"));
        optionalFile(Path.of("b"));
        safeClose(() -> {});
    }
}

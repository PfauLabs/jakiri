package demo;

import java.io.*;
import java.nio.file.*;

public final class Main {
    static int size(byte[] data) throws IOException {
        var file = Files.createTempFile("upload", ".bin"); // bad
        Files.write(file, data);
        return Files.readAllBytes(file).length;
    }

    static long legacy(byte[] data) throws IOException {
        var file = File.createTempFile("upload", ".bin"); // bad
        try (var out = new FileOutputStream(file)) {
            out.write(data);
        }
        return file.length();
    }

    static int deleted(byte[] data) throws IOException {
        var file = Files.createTempFile("upload", ".bin");
        try {
            Files.write(file, data);
            return Files.readAllBytes(file).length;
        } finally {
            Files.deleteIfExists(file);
        }
    }

    static Path returned() throws IOException {
        return Files.createTempFile("upload", ".bin");
    }

    static void handedOver() throws IOException {
        var folder = Files.createTempDirectory("work");
        use(folder.toFile());
    }

    private static void use(File folder) {
        System.out.println(folder.delete());
    }

    static void untilTheEnd() throws IOException {
        var file = File.createTempFile("log", ".txt");
        file.deleteOnExit();
        System.out.println(file.length());
    }

    public static void main(String[] args) throws IOException {
        System.out.println(size(new byte[1]) + legacy(new byte[1]) + deleted(new byte[1]) + "" + returned());
        handedOver();
        untilTheEnd();
    }
}

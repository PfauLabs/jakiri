package demo;

import java.io.*;
import java.util.List;
import java.util.concurrent.*;

public final class Main {
    static String waitsFirst(String file) throws Exception {
        var process = new ProcessBuilder("lint", file).start();
        process.waitFor(); // bad
        return new String(process.getInputStream().readAllBytes());
    }

    static String uselessTimeout(String file) throws Exception {
        var process = new ProcessBuilder("convert", file).redirectErrorStream(true).start();
        var output = new String(process.getInputStream().readAllBytes());
        if (!process.waitFor(5, TimeUnit.SECONDS)) { // bad
            process.destroyForcibly();
        }
        return output;
    }

    static void uselessTimeoutByLine(String file) throws Exception {
        var process = Runtime.getRuntime().exec(new String[] {"convert", file});
        try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                System.out.println(line);
            }
        }
        process.waitFor(5, TimeUnit.SECONDS); // bad
    }

    static String version() throws Exception {
        var process = new ProcessBuilder("convert", "--version").start();
        process.waitFor();
        return new String(process.getInputStream().readAllBytes());
    }

    static String firstLine(String file) throws Exception {
        var process = new ProcessBuilder("convert", file).start();
        var line = process.inputReader().readLine();
        process.waitFor(5, TimeUnit.SECONDS);
        return line;
    }

    static String withoutTimeout(String file) throws Exception {
        var process = new ProcessBuilder("convert", file).start();
        var output = new String(process.getInputStream().readAllBytes());
        process.waitFor();
        return output;
    }

    static String inThread(String file) throws Exception {
        var process = new ProcessBuilder("convert", file).start();
        var output = CompletableFuture.supplyAsync(() -> read(process));
        process.waitFor(5, TimeUnit.SECONDS);
        return output.getNow("");
    }

    static String toFile(String file, File output) throws Exception {
        var process = new ProcessBuilder("convert", file).redirectOutput(output).start();
        process.waitFor(5, TimeUnit.SECONDS);
        return new String(process.getInputStream().readAllBytes());
    }

    static void oneByOne(List<String> files) throws Exception {
        for (var file : files) {
            var process = new ProcessBuilder("convert", file).start();
            process.waitFor(); // bad
            System.out.println(new String(process.getInputStream().readAllBytes()));
        }
    }

    static void inTurns(String file) throws Exception {
        var process = new ProcessBuilder("convert", file).start();
        while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
            process.getInputStream().readAllBytes();
        }
    }

    static void onlyWhatIsReady(String file) throws Exception {
        var process = new ProcessBuilder("convert", file).start();
        var reader = process.inputReader();
        while (reader.ready()) {
            System.out.println(reader.readLine());
        }
        process.waitFor(5, TimeUnit.SECONDS);
    }

    private static String read(Process process) {
        try {
            return new String(process.getInputStream().readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println(waitsFirst(args[0]) + uselessTimeout(args[0]) + version() + firstLine(args[0]));
        System.out.println(withoutTimeout(args[0]) + inThread(args[0]) + toFile(args[0], new File(args[1])));
        uselessTimeoutByLine(args[0]);
        inTurns(args[0]);
        oneByOne(List.of(args));
        onlyWhatIsReady(args[0]);
    }
}

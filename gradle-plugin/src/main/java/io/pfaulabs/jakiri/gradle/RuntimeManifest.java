package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.Outcome;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Shared manifest parsing, CSV option splitting, and binary {@link Outcome} framing for the
 * Gradle plugin and its isolated worker.
 */
@UtilityClass
final class RuntimeManifest {
    private static final int OUTCOME_MAGIC = 0x4A4B4F55; // "JKOU"

    static List<String> parseJarNames(String manifest) {
        var names = new ArrayList<String>();
        manifest.lines().forEach(raw -> {
            var line = raw.trim();
            if (!line.isEmpty()) {
                var eq = line.indexOf('=');
                names.add(eq > 0 ? line.substring(0, eq) : line);
            }
        });
        return List.copyOf(names);
    }

    static void addCsvEntries(@Nullable String raw, Collection<String> out) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        for (var part : raw.split(",", -1)) {
            var trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
    }

    static void writeOutcome(Path file, Outcome outcome) throws IOException {
        var parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))) {
            out.writeInt(OUTCOME_MAGIC);
            out.writeInt(outcome.exitCode());
            writeUtf8(out, outcome.stdout());
            writeUtf8(out, outcome.stderr());
        }
    }

    static Outcome readOutcome(Path file) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != OUTCOME_MAGIC) {
                throw new IOException("corrupt jakiri worker outcome header");
            }
            var exitCode = in.readInt();
            var stdout = readUtf8(in);
            var stderr = readUtf8(in);
            return new Outcome(exitCode, stdout, stderr);
        }
    }

    private static void writeUtf8(DataOutputStream out, String text) throws IOException {
        var bytes = text.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readUtf8(DataInputStream in) throws IOException {
        var len = in.readInt();
        if (len < 0) {
            throw new IOException("corrupt jakiri worker stream length: " + len);
        }
        var bytes = in.readNBytes(len);
        if (bytes.length != len) {
            throw new IOException("truncated jakiri worker stream");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }
}

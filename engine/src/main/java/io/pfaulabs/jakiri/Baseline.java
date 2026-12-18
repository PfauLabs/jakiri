package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.ToolError;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Reads and writes OneMoreLint v1 baseline files ({@code { "version": 1, "findings": [...] }}).
 */
@UtilityClass
final class Baseline {
    private static final int VERSION = 1;

    static Set<String> readFingerprints(Path path) {
        if (!Files.isRegularFile(path)) {
            throw new ToolError("baseline file does not exist: " + path);
        }
        try {
            var text = Files.readString(path, StandardCharsets.UTF_8);
            var root = Json.parseObject(text);
            for (var k : root.fields().keySet()) {
                if (!k.equals("version") && !k.equals("findings")) {
                    throw new ToolError("baseline " + path + ": unknown field `" + k + "`");
                }
            }
            var ver = root.intOrNull("version");
            if (ver == null || ver != VERSION) {
                throw new ToolError("baseline " + path + ": unsupported version " + ver + " (expected " + VERSION + ")");
            }
            var fps = new TreeSet<String>();
            for (var v : root.array("findings").items()) {
                if (!(v instanceof Json.Obj o)) {
                    throw new ToolError("baseline " + path + ": finding entry must be an object");
                }
                for (var k : o.fields().keySet()) {
                    if (!k.equals("rule") && !k.equals("key") && !k.equals("fingerprint")) {
                        throw new ToolError("baseline " + path + ": unknown entry field `" + k + "`");
                    }
                }
                fps.add(o.requireString("fingerprint"));
            }
            return fps;
        } catch (IllegalArgumentException e) {
            throw new ToolError("invalid baseline " + path + ": " + e.getMessage(), e);
        } catch (IOException e) {
            throw new ToolError("cannot read baseline " + path + ": " + e.getMessage(), e);
        }
    }

    static int write(Path path, List<Finding.Item> findings) {
        var seenFp = new TreeSet<String>();
        var sorted = findings.stream()
                .sorted(Comparator.comparing((Finding.Item f) -> f.rule().name())
                        .thenComparing(Finding.Item::key)
                        .thenComparing(Finding.Item::fingerprint))
                .toList();
        var arr = Json.arr();
        var written = 0;
        for (var f : sorted) {
            var fp = f.fingerprint();
            if (seenFp.add(fp)) {
                arr.add(Json.obj()
                        .put("rule", f.rule().name())
                        .put("key", f.key())
                        .put("fingerprint", fp)
                        .build());
                written++;
            }
        }
        var root = Json.obj()
                .put("version", VERSION)
                .put("findings", arr.build())
                .build();
        try {
            writeAtomic(path, Json.stringifyPretty(root));
            return written;
        } catch (IOException e) {
            throw new ToolError("cannot write baseline " + path + ": " + e.getMessage(), e);
        }
    }

    private static void writeAtomic(Path path, String content) throws IOException {
        var parent = path.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        var tmp = Files.createTempFile(parent, path.getFileName() + ".", ".tmp");
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}

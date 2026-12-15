package io.github.onemorelint.jakiri;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.ToolError;
import io.github.onemorelint.jakiri.semantic.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Reads and writes OneMoreLint v1 baseline files ({@code { "version": 1, "findings": [...] }}).
 */
final class Baseline {
    private static final int VERSION = 1;

    private Baseline() {}

    private record Entry(String rule, String key, String fingerprint) implements Comparable<Entry> {
        @Override
        public int compareTo(Entry o) {
            int c = rule.compareTo(o.rule);
            if (c != 0) return c;
            c = key.compareTo(o.key);
            if (c != 0) return c;
            return fingerprint.compareTo(o.fingerprint);
        }
    }

    static Set<String> readFingerprints(Path path) {
        if (!Files.isRegularFile(path)) {
            throw new ToolError("baseline file does not exist: " + path);
        }
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            Json.Obj root = Json.parseObject(text);
            for (String k : root.fields().keySet()) {
                if (!k.equals("version") && !k.equals("findings")) {
                    throw new ToolError("baseline " + path + ": unknown field `" + k + "`");
                }
            }
            Integer ver = root.intOrNull("version");
            if (ver == null || ver != VERSION) {
                throw new ToolError("baseline " + path + ": unsupported version " + ver + " (expected " + VERSION + ")");
            }
            Set<String> fps = new TreeSet<>();
            for (Json.Value v : root.array("findings").items()) {
                if (!(v instanceof Json.Obj o)) {
                    throw new ToolError("baseline " + path + ": finding entry must be an object");
                }
                for (String k : o.fields().keySet()) {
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
        Set<Entry> entries = new TreeSet<>();
        Set<String> seenFp = new TreeSet<>();
        List<Finding.Item> sorted = findings.stream()
                .sorted(Comparator.comparing((Finding.Item f) -> f.rule().name())
                        .thenComparing(Finding.Item::key)
                        .thenComparing(Finding.Item::fingerprint))
                .toList();
        for (Finding.Item f : sorted) {
            String fp = f.fingerprint();
            if (seenFp.add(fp)) {
                entries.add(new Entry(f.rule().name(), f.key(), fp));
            }
        }

        Json.ArrBuilder arr = Json.arr();
        for (Entry e : entries) {
            arr.add(Json.obj()
                    .put("rule", e.rule())
                    .put("key", e.key())
                    .put("fingerprint", e.fingerprint())
                    .build());
        }
        Json.Obj root = Json.obj()
                .put("version", VERSION)
                .put("findings", arr.build())
                .build();
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.writeString(path, Json.stringifyPretty(root), StandardCharsets.UTF_8);
            return entries.size();
        } catch (IOException e) {
            throw new ToolError("cannot write baseline " + path + ": " + e.getMessage(), e);
        }
    }
}

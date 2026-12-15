package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.FileEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Reports package directories containing more than 30 production Java source files directly.
 */
public final class WideDirectoryRule {
    private static final int LIMIT = 30;

    private WideDirectoryRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("wide-directory");
        Map<String, List<String>> filesByDir = new TreeMap<>();

        for (FileEntry fe : program.filesByPath.values()) {
            if (fe.unit().isTest() || fe.file().isTestFile() || fe.file().isGenerated()) {
                continue;
            }
            String path = fe.file().path();
            int slash = path.lastIndexOf('/');
            String dir = slash >= 0 ? path.substring(0, slash) : ".";
            filesByDir.computeIfAbsent(dir, k -> new ArrayList<>()).add(path);
        }

        List<Finding.Item> findings = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : filesByDir.entrySet()) {
            List<String> files = e.getValue();
            if (files.size() <= LIMIT) {
                continue;
            }
            String dir = e.getKey();
            String firstFile = files.get(0);
            findings.add(new Finding.Item(
                    rule,
                    dir,
                    "directory `" + dir + "` has " + files.size() + " production Java files (limit " + LIMIT + ")",
                    new Pos(firstFile, 0, 0, 1, 1, 1, 1),
                    List.of(files.size() + " `.java` files directly inside `" + dir + "`"),
                    "group related classes into subpackages by feature or layer",
                    "flat package layout is intentional (e.g. package-private visibility across types) — suppress with `// jakiri-ignore-file[wide-directory]: <reason>`",
                    null
            ));
        }

        return findings;
    }
}

package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/**
 * Reports package directories containing more than 30 production Java source files directly.
 */
@UtilityClass
public final class WideDirectoryRule {
    private static final int LIMIT = 30;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var filesByDir = new TreeMap<String, List<String>>();

        for (var fe : program.filesByPath.values()) {
            if (!Program.isProductionFile(fe)) {
                continue;
            }
            var path = fe.file().path();
            var slash = path.lastIndexOf('/');
            var fileName = slash >= 0 ? path.substring(slash + 1) : path;
            if (fileName.equals("package-info.java") || fileName.equals("module-info.java")) {
                continue;
            }
            var dir = slash >= 0 ? path.substring(0, slash) : ".";
            filesByDir.computeIfAbsent(dir, k -> new ArrayList<>()).add(path);
        }

        var findings = new ArrayList<Finding.Item>();
        for (var e : filesByDir.entrySet()) {
            var files = e.getValue();
            if (files.size() <= LIMIT) {
                continue;
            }
            var dir = e.getKey();
            var firstFile = files.getFirst();
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(dir)
                    .message("directory `" + dir + "` has " + files.size() + " production Java files (limit " + LIMIT
                            + ")")
                    .pos(new Pos(firstFile, 0, 0, 1, 1, 1, 1))
                    .evidence(List.of(files.size() + " `.java` files directly inside `" + dir + "`"))
                    .fix("group related classes into subpackages by feature or layer")
                    .legitIf(
                            "flat package layout is intentional (e.g. package-private visibility across types) — suppress with `"
                                    + rule.fileSuppression() + "`")
                    .build());
        }

        return findings;
    }
}

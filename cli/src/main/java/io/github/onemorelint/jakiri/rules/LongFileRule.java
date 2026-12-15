package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.FileEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.List;

/**
 * Reports production Java source files exceeding 800 lines of non-comment code.
 */
public final class LongFileRule {
    private static final int LIMIT = 800;

    private LongFileRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("long-file");
        List<Finding.Item> findings = new ArrayList<>();

        for (FileEntry fe : program.filesByPath.values()) {
            if (fe.unit().isTest() || fe.file().isTestFile() || fe.file().isGenerated()) {
                continue;
            }
            if (fe.file().codeLines() <= LIMIT) {
                continue;
            }
            findings.add(new Finding.Item(
                    rule,
                    fe.file().path(),
                    "file `" + fe.file().path() + "` has " + fe.file().codeLines() + " lines of code (limit " + LIMIT + ")",
                    new Pos(fe.file().path(), 0, 0, 1, 1, 1, 1),
                    List.of(fe.file().codeLines() + " non-comment, non-blank code lines"),
                    "split cohesive responsibilities into separate top-level classes",
                    "this file is a cohesive parser, table, or state machine better kept together — suppress with `// jakiri-ignore-file[long-file]: <reason>`",
                    null
            ));
        }

        return findings;
    }
}

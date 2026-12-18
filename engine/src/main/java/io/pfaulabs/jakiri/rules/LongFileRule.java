package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports production Java source files exceeding 800 lines of non-comment code.
 */
@UtilityClass
public final class LongFileRule {
    private static final int LIMIT = 800;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        for (var fe : program.filesByPath.values()) {
            if (!Program.isProductionFile(fe)) {
                continue;
            }
            if (fe.file().codeLines() <= LIMIT) {
                continue;
            }
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(fe.file().path())
                    .message("file `" + fe.file().path() + "` has " + fe.file().codeLines() + " lines of code (limit "
                            + LIMIT + ")")
                    .pos(new Pos(fe.file().path(), 0, 0, 1, 1, 1, 1))
                    .evidence(List.of(fe.file().codeLines() + " non-comment, non-blank code lines"))
                    .fix("split cohesive responsibilities into separate top-level classes")
                    .legitIf(
                            "this file is a cohesive parser, table, or state machine better kept together — suppress with `"
                                    + rule.fileSuppression() + "`")
                    .build());
        }

        return findings;
    }
}

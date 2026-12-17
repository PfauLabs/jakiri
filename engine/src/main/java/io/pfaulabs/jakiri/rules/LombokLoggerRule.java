package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports hand-written {@code private static final} logger fields initialized for the enclosing
 * class in Lombok-enabled modules.
 */
@UtilityClass
public final class LombokLoggerRule {
    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("lombok-logger");
        var findings = new ArrayList<Finding.Item>();

        BoilerplateRulesSupport.forEachLiveClass(program, true, (entry, cs) -> {
            if (cs.loggerFields().isEmpty() || cs.hasAnyLombok(BoilerplateRulesSupport.LOMBOK_LOGGER_ANNOTATIONS)) {
                return;
            }
            var d = entry.decl();
            for (var lf : cs.loggerFields()) {
                var ann = lf.kind().annotation();
                var renameNote = lf.fieldName().equals("log")
                        ? ""
                        : " (and rename `" + lf.fieldName() + "` references to `log`)";
                findings.add(new Finding.Item(
                        rule,
                        lf.fieldKey(),
                        "hand-written logger field `" + d.fqName() + "." + lf.fieldName()
                                + "` can be replaced with Lombok `" + ann + "`",
                        lf.pos(),
                        List.of(
                                "standard `private static final` logger initialized for enclosing class `" + d.name() + "`",
                                "Lombok is present on this unit's annotation processor path"
                        ),
                        "annotate `" + d.name() + "` with `" + ann + "` and delete field `" + lf.fieldName() + "`" + renameNote,
                        "the logger uses a custom topic/visibility or a non-standard field name required by tooling — suppress with `"
                                + rule.suppression() + "`",
                        null
                ));
            }
        });
        return findings;
    }
}

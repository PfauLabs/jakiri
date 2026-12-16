package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports static-only utility classes in Lombok-enabled modules that can be annotated with
 * {@code @UtilityClass}.
 */
@UtilityClass
public final class LombokUtilityClassRule {
    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("lombok-utility-class");
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.CLASS || !program.isLive(d.key())) continue;
            var cs = program.classStructuresByKey.get(d.key());
            if (cs == null || !BoilerplateRulesSupport.isUtilityClassCandidate(program, entry, cs)) continue;

            var ctorEvidence = cs.constructors().isEmpty()
                    ? "`final` class with 0 `new` instantiations across the build"
                    : "hand-written private no-arg constructor preventing instantiation";

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "static-only utility class `" + d.fqName() + "` can use Lombok `@UtilityClass`",
                    d.pos(),
                    List.of(
                            cs.staticFieldCount() + " static field(s), " + cs.staticMethodCount()
                                    + " static method(s), 0 instance members, 0 subclasses",
                            ctorEvidence
                    ),
                    "annotate `" + d.name() + "` with `@lombok.experimental.UtilityClass` and remove the hand-written private constructor",
                    "the class needs custom instantiation, reflection, or avoids experimental Lombok annotations — suppress with `"
                            + rule.suppression() + "`",
                    null
            ));
        }
        return findings;
    }
}

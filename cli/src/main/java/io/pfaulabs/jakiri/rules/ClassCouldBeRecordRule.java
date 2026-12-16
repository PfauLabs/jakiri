package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AccessorStyle;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports immutable data-carrier classes with 0 subclasses in the whole program (on Java 16+)
 * that can be replaced with a Java {@code record}.
 */
@UtilityClass
public final class ClassCouldBeRecordRule {
    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("class-could-be-record");
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.CLASS || !program.isLive(d.key())) continue;
            var cs = program.classStructuresByKey.get(d.key());
            if (cs == null || !BoilerplateRulesSupport.isRecordCandidate(program, entry, cs)) continue;

            var fieldCount = cs.instanceFields().size();
            var hasBeanGetters = cs.accessors().stream()
                    .anyMatch(a -> (a.style() == AccessorStyle.STANDARD_GET || a.style() == AccessorStyle.STANDARD_IS)
                            && BoilerplateRulesSupport.isEligibleAccessor(a));
            var getterNote = hasBeanGetters
                    ? " and update internal `getX()`/`isX()` call sites to record component accessors `x()`"
                    : "";

            var evidence = new ArrayList<String>();
            evidence.add(fieldCount + " final instance field(s), extends `java.lang.Object`, 0 subclasses across all modules and tests");
            evidence.add("Java " + entry.unit().effectiveLanguageLevel()
                    + " unit; all fields exposed as a data carrier with record-compatible constructor(s)");

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "immutable data-carrier class `" + d.fqName() + "` can be replaced with a Java `record`",
                    d.pos(),
                    evidence,
                    "convert `" + d.name() + "` to `record " + d.name() + "(...)`" + getterNote,
                    "the class needs subclassing, lazy/cached mutable fields, or binary-compatible JavaBean getters — suppress with `"
                            + rule.suppression() + "`",
                    null
            ));
        }
        return findings;
    }
}

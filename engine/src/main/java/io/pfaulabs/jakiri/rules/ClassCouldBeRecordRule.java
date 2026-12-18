package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.BoilerplateTier;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports immutable data-carrier classes with 0 subclasses in the whole program (on Java 16+)
 * that can be replaced with a Java {@code record}.
 */
@UtilityClass
public final class ClassCouldBeRecordRule {
    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        BoilerplateRulesSupport.forEachLiveClass(program, false, (entry, cs) -> {
            if (BoilerplateRulesSupport.tier(program, entry, cs) != BoilerplateTier.RECORD) return;
            var d = entry.decl();
            var hasBeanGetters = cs.accessors().stream()
                    .anyMatch(a -> a.style().isStandardBeanGetter()
                            && a.isEligibleForLombok()
                            && !BoilerplateRulesSupport.hasFluentGetterForField(cs, a.fieldName()));
            var getterNote = hasBeanGetters
                    ? " and update internal `getX()`/`isX()` call sites to record component accessors `x()`"
                    : "";

            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key())
                    .message("immutable data-carrier class `" + d.fqName() + "` can be replaced with a Java `record`")
                    .pos(d.pos())
                    .evidence(
                            List.of(
                                    cs.instanceFields().size()
                                            + " final instance field(s), extends `java.lang.Object`, 0 subclasses across all modules and tests",
                                    "Java " + entry.unit().effectiveLanguageLevel()
                                            + " unit; all fields exposed as a data carrier with record-compatible constructor(s)"))
                    .fix("convert `" + d.name() + "` to `record " + d.name() + "(...)`" + getterNote)
                    .legitIf(
                            "the class needs subclassing, lazy/cached mutable fields, or binary-compatible JavaBean getters — suppress with `"
                                    + rule.suppression() + "`")
                    .build());
        });
        return findings;
    }
}

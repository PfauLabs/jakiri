package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports hand-written pure field-assignment or empty constructors in Lombok-enabled modules
 * that can be replaced with {@code @RequiredArgsConstructor}, {@code @AllArgsConstructor}, or
 * {@code @NoArgsConstructor}.
 */
@UtilityClass
public final class LombokConstructorRule {
    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("lombok-constructor");
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.CLASS || !program.isLive(d.key()) || !entry.unit().hasLombok()) continue;
            var cs = program.classStructuresByKey.get(d.key());
            if (cs == null || cs.constructors().isEmpty()) continue;

            if (BoilerplateRulesSupport.isHandledByHigherPriorityRule(program, entry, cs)) {
                continue;
            }

            var hasOtherLombokCtor = cs.lombokAnnotations().contains("AllArgsConstructor")
                    || cs.lombokAnnotations().contains("RequiredArgsConstructor")
                    || cs.lombokAnnotations().contains("Builder")
                    || cs.lombokAnnotations().contains("SuperBuilder");

            for (var ctor : cs.constructors()) {
                if (ctor.hasAnnotations() || ctor.hasAnnotatedParams()
                        || ctor.callsSuperWithArgs() || ctor.callsThis()) {
                    continue;
                }
                if (ctor.visibility() == Visibility.PRIVATE && !cs.builderCandidates().isEmpty()) {
                    continue;
                }

                String suggestion = null;
                String reason = null;
                var accessSuffix = BoilerplateRulesSupport.accessLevelSuffix(ctor.visibility());

                // Priority 1: @RequiredArgsConstructor (preferred even when all fields are final)
                if (ctor.isPureFieldAssignment() && ctor.paramCount() >= 1
                        && ctor.assignsAllRequiredFieldsInOrder()) {
                    if (!cs.lombokAnnotations().contains("RequiredArgsConstructor")
                            && !cs.lombokAnnotations().contains("AllArgsConstructor")
                            && !cs.lombokAnnotations().contains("Data")
                            && !cs.lombokAnnotations().contains("Value")) {
                        suggestion = "@RequiredArgsConstructor" + accessSuffix;
                        reason = "assigns all " + ctor.paramCount()
                                + " uninitialized final/@NonNull field(s) in declaration order";
                    }
                } else if (ctor.isPureFieldAssignment() && ctor.paramCount() >= 1
                        && ctor.assignsAllLombokFieldsInOrder()) {
                    // Priority 2: @AllArgsConstructor
                    if (!cs.lombokAnnotations().contains("AllArgsConstructor")
                            && !cs.lombokAnnotations().contains("Value")) {
                        suggestion = "@AllArgsConstructor" + accessSuffix;
                        reason = "assigns all " + ctor.paramCount() + " non-final/uninitialized instance field(s) in declaration order";
                    }
                } else if (ctor.paramCount() == 0 && ctor.isEmptyBody()) {
                    // Skip Throwable/Exception subclasses and pure super(...)-delegating subclass hierarchies
                    if (BoilerplateRulesSupport.isThrowableSubclass(program, d)) continue;
                    var onlySuperDelegatingOthers = !cs.extendsObject()
                            && !hasOtherLombokCtor
                            && cs.constructors().size() > 1
                            && cs.constructors().stream().allMatch(c -> c == ctor || c.callsSuperWithArgs());
                    // Skip private anti-instantiation guard on static/namespace classes (e.g. Main or record holders)
                    var isPrivateGuardOnly = ctor.visibility() == Visibility.PRIVATE
                            && cs.instanceFields().isEmpty()
                            && cs.instanceMethodCount() == 0
                            && cs.constructors().size() == 1
                            && !hasOtherLombokCtor;
                    // Priority 3: @NoArgsConstructor when another ctor exists or visibility differs from class
                    var needsExplicitNoArg = !isPrivateGuardOnly
                            && !onlySuperDelegatingOthers
                            && (cs.constructors().size() > 1
                            || hasOtherLombokCtor
                            || ctor.visibility() != d.visibility());
                    if (needsExplicitNoArg && !cs.lombokAnnotations().contains("NoArgsConstructor")) {
                        suggestion = "@NoArgsConstructor" + accessSuffix;
                        reason = "empty no-arg constructor with " + ctor.visibility().name().toLowerCase() + " visibility";
                    }
                }

                if (suggestion == null) continue;
                findings.add(new Finding.Item(
                        rule,
                        ctor.key(),
                        "hand-written constructor in `" + d.fqName() + "` can be replaced with Lombok `" + suggestion + "`",
                        ctor.pos(),
                        List.of(
                                reason,
                                "no constructor/parameter annotations, validation logic, or `super(...)` delegation"
                        ),
                        "annotate `" + d.name() + "` with `" + suggestion + "` and delete the hand-written constructor",
                        "explicit constructor is required for Javadoc, parameter names/annotations, or DI tooling — suppress with `"
                                + rule.suppression() + "`",
                        null
                ));
            }
        }
        return findings;
    }
}

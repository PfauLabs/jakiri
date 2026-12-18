package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.BoilerplateTier;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.ClassStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.CtorStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports hand-written pure field-assignment or empty constructors in Lombok-enabled modules
 * that can be replaced with {@code @RequiredArgsConstructor}, {@code @AllArgsConstructor}, or
 * {@code @NoArgsConstructor}.
 */
@UtilityClass
public final class LombokConstructorRule {
    private static final Set<String> OTHER_LOMBOK_CTORS =
            Set.of("AllArgsConstructor", "RequiredArgsConstructor", "Builder", "SuperBuilder");
    private static final Set<String> REQUIRED_CTOR_BLOCKERS =
            Set.of("RequiredArgsConstructor", "AllArgsConstructor", "Data", "Value");
    private static final Set<String> ALL_ARGS_BLOCKERS = Set.of("AllArgsConstructor", "Value");

    private record CtorSuggestion(String annotation, String reason) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        BoilerplateRulesSupport.forEachLiveClass(program, true, (entry, cs) -> {
            if (cs.constructors().isEmpty()
                    || BoilerplateRulesSupport.tier(program, entry, cs) != BoilerplateTier.NONE) {
                return;
            }
            var d = entry.decl();
            var hasOtherLombokCtor = cs.hasAnyLombok(OTHER_LOMBOK_CTORS);
            for (var ctor : cs.constructors()) {
                var match = classifyConstructor(program, d, cs, ctor, hasOtherLombokCtor);
                if (match == null) continue;
                findings.add(Finding.Item.builder()
                        .rule(rule)
                        .key(ctor.key())
                        .message("hand-written constructor in `" + d.fqName() + "` can be replaced with Lombok `"
                                + match.annotation() + "`")
                        .pos(ctor.pos())
                        .evidence(List.of(
                                match.reason(),
                                "no constructor/parameter annotations, validation logic, or `super(...)` delegation"))
                        .fix("annotate `" + d.name() + "` with `" + match.annotation()
                                + "` and delete the hand-written constructor")
                        .legitIf(
                                "explicit constructor is required for Javadoc, parameter names/annotations, or DI tooling — suppress with `"
                                        + rule.suppression() + "`")
                        .build());
            }
        });
        return findings;
    }

    private static @Nullable CtorSuggestion classifyConstructor(
            Program program, DeclFact d, ClassStructureFact cs, CtorStructureFact ctor, boolean hasOtherLombokCtor) {
        if (!ctor.isUnannotated() || ctor.callsSuperWithArgs() || ctor.callsThis()) return null;
        if (ctor.visibility() == Visibility.PRIVATE && !cs.builderCandidates().isEmpty()) return null;

        var accessSuffix = BoilerplateRulesSupport.accessLevelSuffix(ctor.visibility());
        if (ctor.isPureFieldAssignment() && ctor.paramCount() >= 1) {
            if (ctor.assignsAllRequiredFieldsInOrder() && !cs.hasAnyLombok(REQUIRED_CTOR_BLOCKERS)) {
                return new CtorSuggestion(
                        "@RequiredArgsConstructor" + accessSuffix,
                        "assigns all " + ctor.paramCount()
                                + " uninitialized final/@NonNull field(s) in declaration order");
            }
            if (ctor.assignsAllLombokFieldsInOrder() && !cs.hasAnyLombok(ALL_ARGS_BLOCKERS)) {
                return new CtorSuggestion(
                        "@AllArgsConstructor" + accessSuffix,
                        "assigns all " + ctor.paramCount()
                                + " non-final/uninitialized instance field(s) in declaration order");
            }
            return null;
        }
        if (ctor.paramCount() == 0
                && ctor.isEmptyBody()
                && isNoArgCandidate(program, d, cs, ctor, hasOtherLombokCtor)) {
            return new CtorSuggestion(
                    "@NoArgsConstructor" + accessSuffix,
                    "empty no-arg constructor with " + ctor.visibility().name().toLowerCase(Locale.ROOT)
                            + " visibility");
        }
        return null;
    }

    private static boolean isNoArgCandidate(
            Program program, DeclFact d, ClassStructureFact cs, CtorStructureFact ctor, boolean hasOtherLombokCtor) {
        if (cs.hasLombok("NoArgsConstructor") || BoilerplateRulesSupport.isThrowableSubclass(program, d)) {
            return false;
        }
        var onlySuperDelegatingOthers = !cs.extendsObject()
                && !hasOtherLombokCtor
                && cs.constructors().size() > 1
                && cs.constructors().stream().allMatch(c -> c.equals(ctor) || c.callsSuperWithArgs());
        var isPrivateGuardOnly = ctor.visibility() == Visibility.PRIVATE
                && cs.instanceFields().isEmpty()
                && cs.instanceMethodCount() == 0
                && cs.constructors().size() == 1
                && !hasOtherLombokCtor;
        return !isPrivateGuardOnly
                && !onlySuperDelegatingOthers
                && (cs.constructors().size() > 1 || hasOtherLombokCtor || ctor.visibility() != d.visibility());
    }
}

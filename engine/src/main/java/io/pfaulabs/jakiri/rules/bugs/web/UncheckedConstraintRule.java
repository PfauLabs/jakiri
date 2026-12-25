package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Components;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.ParamFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports request bodies with constraints such as `@NotNull` that nothing checks, since `@Valid` is missing.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UncheckedConstraintRule {
    private static final Set<String> BODIES = Set.of("RequestBody", "ModelAttribute", "RequestPart", "Body");
    private static final Set<String> CHECKED = Set.of("Valid", "Validated", "ConvertGroup");

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UncheckedConstraintRule(program, program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            var handler = entry.decl();
            if (handler.kind() != DeclKind.METHOD || !Components.isHandler(handler) || check.validatesItself(handler)) {
                continue;
            }
            for (var parameter : handler.params()) {
                var constrained = isUncheckedBody(parameter)
                        ? check.constrained(parameter.type().fqName())
                        : null;
                if (constrained != null) {
                    findings.add(check.finding(handler, parameter, constrained));
                }
            }
        }
        return findings;
    }

    private static boolean isUncheckedBody(ParamFact parameter) {
        var names =
                parameter.annotationFqNames().stream().map(Program::simpleName).toList();
        return names.stream().anyMatch(BODIES::contains) && names.stream().noneMatch(CHECKED::contains);
    }

    /// A field of the class that has a constraint, or null.
    private @Nullable DeclFact constrained(String type) {
        for (var member : program.declsByOwner.getOrDefault(type, List.of())) {
            var field = member.decl();
            if (field.kind() == DeclKind.FIELD
                    && field.annotations().stream().anyMatch(UncheckedConstraintRule::isConstraint)) {
                return field;
            }
        }
        return null;
    }

    private static boolean isConstraint(AnnotationFact annotation) {
        return annotation.fqName().contains(".validation.constraints.")
                || annotation.fqName().startsWith("org.hibernate.validator.constraints.");
    }

    /// Whether the handler calls a validator on its own, itself or in the methods that it calls.
    private boolean validatesItself(DeclFact handler) {
        var method = flow.program().method(handler.key());
        return method != null
                && method.code().stream()
                        .anyMatch(i -> i.isCall()
                                && (i.name().toLowerCase(Locale.ROOT).startsWith("valid")
                                        || flow.functions().startedBy(method, i).stream()
                                                .flatMap(m -> m.code().stream())
                                                .anyMatch(c -> c.symbol().contains(".validation.Validator#validate"))));
    }

    private Finding.Item finding(DeclFact handler, ParamFact parameter, DeclFact constrained) {
        var annotation = constrained.annotations().stream()
                .filter(UncheckedConstraintRule::isConstraint)
                .findFirst()
                .map(a -> "`@" + a.simpleName() + "`")
                .orElseThrow();
        return Finding.Item.builder()
                .rule(rule)
                .key(handler.key() + "#" + parameter.name())
                .message("nothing checks the constraints of `" + parameter.name() + "`, since `@Valid` is missing")
                .pos(parameter.pos())
                .evidence(List.of(
                        annotation + " on `" + constrained.name() + "` has no effect here ("
                                + constrained.pos().location() + ")",
                        "a request that breaks it gets through to the code"))
                .fix("write `@Valid` before the parameter")
                .autofix(new Finding.Rewrite(
                        parameter.pos(),
                        "\\A",
                        "@Valid ",
                        constrained.annotations().stream()
                                        .anyMatch(a -> a.fqName().startsWith("javax."))
                                ? "javax.validation.Valid"
                                : "jakarta.validation.Valid"))
                .legitIf("something else checks the object — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.ArgNullability;
import io.pfaulabs.jakiri.semantic.Facts.CallFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.ReturnNullability;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;

/**
 * Reports internal methods/constructors whose {@code @Nullable} or {@code Optional<T>} parameters
 * or return types are never actually null/empty across every call site or return path in the build.
 */
@UtilityClass
public final class OverwideContractRule {

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.METHOD && d.kind() != DeclKind.CONSTRUCTOR) {
                continue;
            }
            var checkParams = hasCheckableParam(d);
            var checkReturn = hasCheckableReturn(d);
            if (!checkParams && !checkReturn) {
                continue;
            }
            if (!program.isLive(d.key())
                    || program.isExternalApi(entry)
                    || program.rootKeys.contains(d.key())
                    || program.hasFrameworkBindingAnnotation(d)
                    || program.facts.externalRefs().bytecodeMethods().contains(d.key())
                    || d.isOverride()
                    || !program.overridesBySuperKey
                            .getOrDefault(d.key(), Set.of())
                            .isEmpty()) {
                continue;
            }
            if (checkParams) {
                checkParameters(program, rule, d, findings);
            }
            if (checkReturn) {
                checkReturnType(rule, d, findings);
            }
        }
        return findings;
    }

    private static boolean hasCheckableParam(DeclFact d) {
        for (var param : d.params()) {
            if (param.type().isNullableAnnotated() || param.type().isOptional()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCheckableReturn(DeclFact d) {
        return d.kind() == DeclKind.METHOD
                && d.returnType() != null
                && d.body() != null
                && d.body().hasBody()
                && (d.returnType().isNullableAnnotated() || d.returnType().isOptional());
    }

    private static void checkParameters(Program program, Rules.Rule rule, DeclFact d, List<Finding.Item> findings) {
        // Skip methods used via method reference (call arguments not directly visible)
        if (program.hasMethodRef(d.key())) {
            return;
        }
        var calls = program.callsByTarget.getOrDefault(d.key(), List.of());
        if (calls.isEmpty()) {
            return;
        }
        var lastParamIndex = d.params().size() - 1;
        for (var param : d.params()) {
            var isLastParam = param.index() == lastParamIndex;
            var paramKey = d.key() + "#param:" + param.name();
            if (param.type().isNullableAnnotated()
                    && allCallArgsMatch(calls, param.index(), isLastParam, ArgNullability.NON_NULL)) {
                Finding.Autofix autofix = param.type().nullableAnnotationPos() != null
                        ? new Finding.StripNullable(param.type().nullableAnnotationPos())
                        : null;
                findings.add(Finding.Item.builder()
                        .rule(rule)
                        .key(paramKey)
                        .message("parameter `" + param.name() + "` of `" + d.fqName()
                                + "` is `@Nullable` but every caller passes a non-null value")
                        .pos(param.pos())
                        .evidence(List.of("checked " + calls.size()
                                + " call site(s) across the build; 0 pass null or a nullable expression"))
                        .fix("remove `@Nullable` from parameter `" + param.name() + "` and delete dead null checks in `"
                                + d.name() + "`")
                        .legitIf("a caller outside this build or future caller may pass null — suppress with `"
                                + rule.suppression() + "`")
                        .autofix(autofix)
                        .build());
            } else if (param.type().isOptional()
                    && allCallArgsMatch(calls, param.index(), isLastParam, ArgNullability.OPTIONAL_OF)) {
                findings.add(Finding.Item.builder()
                        .rule(rule)
                        .key(paramKey)
                        .message("parameter `" + param.name() + "` of `" + d.fqName()
                                + "` is `Optional` but every caller passes `Optional.of(...)`")
                        .pos(param.pos())
                        .evidence(
                                List.of(
                                        "checked " + calls.size()
                                                + " call site(s); all pass `Optional.of(...)`, never `Optional.empty()` or `Optional.ofNullable(...)`"))
                        .fix("change parameter `" + param.name() + "` to the unwrapped value type")
                        .legitIf("future callers will pass `Optional.empty()` — suppress with `" + rule.suppression()
                                + "`")
                        .build());
            }
        }
    }

    private static void checkReturnType(Rules.Rule rule, DeclFact d, List<Finding.Item> findings) {
        var returnType = d.returnType();
        var body = d.body();
        if (returnType == null || body == null || !body.hasBody()) {
            return;
        }
        if (returnType.isNullableAnnotated() && body.returnNullability() == ReturnNullability.ALWAYS_NON_NULL) {
            Finding.Autofix autofix = returnType.nullableAnnotationPos() != null
                    ? new Finding.StripNullable(returnType.nullableAnnotationPos())
                    : null;
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key() + "#return")
                    .message("method `" + d.fqName()
                            + "` is annotated `@Nullable` but every return path produces a non-null value")
                    .pos(d.pos())
                    .evidence(List.of("all return statements in `" + d.name() + "` return guaranteed non-null values"))
                    .fix("remove `@Nullable` from `" + d.name() + "` and simplify null checks at call sites")
                    .legitIf(
                            "the method contract intentionally reserves null for future implementations — suppress with `"
                                    + rule.suppression() + "`")
                    .autofix(autofix)
                    .build());
        } else if (returnType.isOptional() && body.returnNullability() == ReturnNullability.ALWAYS_OPTIONAL_OF) {
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key() + "#return")
                    .message("method `" + d.fqName()
                            + "` returns `Optional` but every return path returns `Optional.of(...)`")
                    .pos(d.pos())
                    .evidence(List.of("every return statement in `" + d.name()
                            + "` wraps a value in `Optional.of(...)` and never returns `Optional.empty()`"))
                    .fix("return the unwrapped value directly instead of `Optional`")
                    .legitIf(
                            "the `Optional` return type matches a broader convention or future absent case — suppress with `"
                                    + rule.suppression() + "`")
                    .build());
        }
    }

    private static boolean allCallArgsMatch(
            List<CallFact> calls, int paramIndex, boolean isLastParam, ArgNullability expected) {
        for (var call : calls) {
            var args = call.argNullabilities();
            if (paramIndex >= args.size()) {
                return false;
            }
            var end = isLastParam ? args.size() : paramIndex + 1;
            for (var i = paramIndex; i < end; i++) {
                if (args.get(i) != expected) {
                    return false;
                }
            }
        }
        return true;
    }
}

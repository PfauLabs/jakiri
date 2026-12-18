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
            if (param.type().isNullableAnnotated()
                    && allCallArgsMatch(calls, param.index(), isLastParam, ArgNullability.NON_NULL)) {
                Finding.Autofix autofix = param.type().nullableAnnotationPos() != null
                        ? new Finding.StripNullable(param.type().nullableAnnotationPos())
                        : null;
                findings.add(new Finding.Item(
                        rule,
                        d.key() + "#param:" + param.name(),
                        "parameter `" + param.name() + "` of `" + d.fqName()
                                + "` is `@Nullable` but every caller passes a non-null value",
                        param.pos(),
                        List.of("checked " + calls.size()
                                + " call site(s) across the build; 0 pass null or a nullable expression"),
                        "remove `@Nullable` from parameter `" + param.name() + "` and delete dead null checks in `"
                                + d.name() + "`",
                        "a caller outside this build or future caller may pass null — suppress with `"
                                + rule.suppression() + "`",
                        autofix));
            } else if (param.type().isOptional()
                    && allCallArgsMatch(calls, param.index(), isLastParam, ArgNullability.OPTIONAL_OF)) {
                findings.add(new Finding.Item(
                        rule,
                        d.key() + "#param:" + param.name(),
                        "parameter `" + param.name() + "` of `" + d.fqName()
                                + "` is `Optional` but every caller passes `Optional.of(...)`",
                        param.pos(),
                        List.of(
                                "checked " + calls.size()
                                        + " call site(s); all pass `Optional.of(...)`, never `Optional.empty()` or `Optional.ofNullable(...)`"),
                        "change parameter `" + param.name() + "` to the unwrapped value type",
                        "future callers will pass `Optional.empty()` — suppress with `" + rule.suppression() + "`",
                        null));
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
            findings.add(new Finding.Item(
                    rule,
                    d.key() + "#return",
                    "method `" + d.fqName()
                            + "` is annotated `@Nullable` but every return path produces a non-null value",
                    d.pos(),
                    List.of("all return statements in `" + d.name() + "` return guaranteed non-null values"),
                    "remove `@Nullable` from `" + d.name() + "` and simplify null checks at call sites",
                    "the method contract intentionally reserves null for future implementations — suppress with `"
                            + rule.suppression() + "`",
                    autofix));
        } else if (returnType.isOptional() && body.returnNullability() == ReturnNullability.ALWAYS_OPTIONAL_OF) {
            findings.add(new Finding.Item(
                    rule,
                    d.key() + "#return",
                    "method `" + d.fqName() + "` returns `Optional` but every return path returns `Optional.of(...)`",
                    d.pos(),
                    List.of("every return statement in `" + d.name()
                            + "` wraps a value in `Optional.of(...)` and never returns `Optional.empty()`"),
                    "return the unwrapped value directly instead of `Optional`",
                    "the `Optional` return type matches a broader convention or future absent case — suppress with `"
                            + rule.suppression() + "`",
                    null));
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

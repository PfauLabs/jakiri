package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.*;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports internal methods/constructors whose {@code @Nullable} or {@code Optional<T>} parameters
 * or return types are never actually null/empty across every call site or return path in the build.
 */
@UtilityClass
public final class OverwideContractRule {

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("overwide-contract");
        List<Finding.Item> findings = new ArrayList<>();

        for (DeclEntry entry : program.prodDecls) {
            DeclFact d = entry.decl();
            if (d.kind() != DeclKind.METHOD && d.kind() != DeclKind.CONSTRUCTOR) {
                continue;
            }
            boolean hasCheckableParam = false;
            for (ParamFact param : d.params()) {
                if (param.type().isNullableAnnotated() || param.type().isOptional()) {
                    hasCheckableParam = true;
                    break;
                }
            }
            boolean hasCheckableReturn = d.kind() == DeclKind.METHOD
                    && d.returnType() != null
                    && d.body() != null
                    && d.body().hasBody()
                    && (d.returnType().isNullableAnnotated() || d.returnType().isOptional());
            if (!hasCheckableParam && !hasCheckableReturn) {
                continue;
            }
            if (!program.isLive(d.key()) || program.isExternalApi(entry)) {
                continue;
            }
            if (d.isOverride() || !program.overridesBySuperKey.getOrDefault(d.key(), java.util.Set.of()).isEmpty()) {
                continue; // Contract is shared with supertype/subtypes
            }

            // 1. Check parameters (@Nullable and Optional<T>)
            if (hasCheckableParam) {
                // Skip methods used via method reference (call arguments not directly visible)
                boolean hasMethodRef = false;
                for (RefFact r : program.refsByTarget.getOrDefault(d.key(), List.of())) {
                    if (r.kind() == RefKind.METHOD_REF) {
                        hasMethodRef = true;
                        break;
                    }
                }
                if (!hasMethodRef) {
                    List<CallFact> calls = program.callsByTarget.getOrDefault(d.key(), List.of());
                    if (!calls.isEmpty()) {
                        for (ParamFact param : d.params()) {
                            if (param.type().isNullableAnnotated()) {
                                if (allCallArgsMatch(calls, param.index(), ArgNullability.NON_NULL)) {
                                    Finding.Autofix autofix = param.type().nullableAnnotationPos() != null
                                            ? new Finding.StripNullable(param.type().nullableAnnotationPos())
                                            : null;
                                    findings.add(new Finding.Item(
                                            rule,
                                            d.key() + "#param:" + param.name(),
                                            "parameter `" + param.name() + "` of `" + d.fqName() + "` is `@Nullable` but every caller passes a non-null value",
                                            param.pos(),
                                            List.of(
                                                    "checked " + calls.size() + " call site(s) across the build; 0 pass null or a nullable expression"
                                            ),
                                            "remove `@Nullable` from parameter `" + param.name() + "` and delete dead null checks in `" + d.name() + "`",
                                            "a caller outside this build or future caller may pass null — suppress with `" + rule.suppression() + "`",
                                            autofix
                                    ));
                                }
                            } else if (param.type().isOptional()) {
                                if (allCallArgsMatch(calls, param.index(), ArgNullability.OPTIONAL_OF)) {
                                    findings.add(new Finding.Item(
                                            rule,
                                            d.key() + "#param:" + param.name(),
                                            "parameter `" + param.name() + "` of `" + d.fqName() + "` is `Optional` but every caller passes `Optional.of(...)`",
                                            param.pos(),
                                            List.of(
                                                    "checked " + calls.size() + " call site(s); all pass `Optional.of(...)`, never `Optional.empty()` or `Optional.ofNullable(...)`"
                                            ),
                                            "change parameter `" + param.name() + "` to the unwrapped value type",
                                            "future callers will pass `Optional.empty()` — suppress with `" + rule.suppression() + "`",
                                            null
                                    ));
                                }
                            }
                        }
                    }
                }
            }

            // 2. Check return type (@Nullable and Optional<T>)
            if (hasCheckableReturn) {
                if (d.returnType().isNullableAnnotated() && d.body().returnNullability() == ReturnNullability.ALWAYS_NON_NULL) {
                    Finding.Autofix autofix = d.returnType().nullableAnnotationPos() != null
                            ? new Finding.StripNullable(d.returnType().nullableAnnotationPos())
                            : null;
                    findings.add(new Finding.Item(
                            rule,
                            d.key() + "#return",
                            "method `" + d.fqName() + "` is annotated `@Nullable` but every return path produces a non-null value",
                            d.pos(),
                            List.of("all return statements in `" + d.name() + "` return guaranteed non-null values"),
                            "remove `@Nullable` from `" + d.name() + "` and simplify null checks at call sites",
                            "the method contract intentionally reserves null for future implementations — suppress with `" + rule.suppression() + "`",
                            autofix
                    ));
                } else if (d.returnType().isOptional() && d.body().returnNullability() == ReturnNullability.ALWAYS_OPTIONAL_OF) {
                    findings.add(new Finding.Item(
                            rule,
                            d.key() + "#return",
                            "method `" + d.fqName() + "` returns `Optional` but every return path returns `Optional.of(...)`",
                            d.pos(),
                            List.of("every return statement in `" + d.name() + "` wraps a value in `Optional.of(...)` and never returns `Optional.empty()`"),
                            "return the unwrapped value directly instead of `Optional`",
                            "the `Optional` return type matches a broader convention or future absent case — suppress with `" + rule.suppression() + "`",
                            null
                    ));
                }
            }
        }

        return findings;
    }

    private static boolean allCallArgsMatch(List<CallFact> calls, int paramIndex, ArgNullability expected) {
        for (CallFact call : calls) {
            if (paramIndex >= call.argNullabilities().size()
                    || call.argNullabilities().get(paramIndex) != expected) {
                return false;
            }
        }
        return true;
    }
}

package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OverwideContractRule;
import io.pfaulabs.jakiri.semantic.Facts.ArgValue;
import io.pfaulabs.jakiri.semantic.Facts.BranchFact;
import io.pfaulabs.jakiri.semantic.Facts.BranchKind;
import io.pfaulabs.jakiri.semantic.Facts.CallFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.ParamFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports parameters that have the same constant value at every call in the build, tests included, while the method
 * branches on them: one side of the branch never runs. {@link OverwideContractRule} finds the parameter that is never
 * null; this is the one that always is, or the flag nobody turns on.
 */
@UtilityClass
public final class ConstantParameterRule {
    private static final int MAX_SHOWN_CALLS = 4;

    private record Candidate(DeclEntry entry, List<CallFact> calls) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var materialized = MaterializedTypes.find(program);
        var candidates = new ArrayList<Candidate>();
        for (var entry : program.prodDecls) {
            var d = entry.decl();
            var owner = d.kind() == DeclKind.CONSTRUCTOR ? program.declsByKey.get(d.ownerKey()) : null;
            if (owner != null
                    && owner.decl().kind() == DeclKind.RECORD
                    && materialized.contains(owner.decl().key())) {
                continue; // a configuration binder or a deserializer calls it too
            }
            var calls = tellingCalls(program, entry);
            if (!calls.isEmpty()) {
                candidates.add(new Candidate(entry, calls));
            }
        }

        var constants = findConstants(candidates);
        var findings = new ArrayList<Finding.Item>();
        for (var candidate : candidates) {
            var d = candidate.entry().decl();
            for (var param : d.params()) {
                var value = constants.get(slot(d.key(), param.index()));
                var branch = value == null ? null : settledBranch(param, value);
                if (value != null && branch != null) {
                    findings.add(finding(program, rule, candidate, param, value, branch));
                }
            }
        }
        return findings;
    }

    /** Every call of a method whose callers are all in the build, or nothing if one may be outside it. */
    private static List<CallFact> tellingCalls(Program program, DeclEntry entry) {
        var d = entry.decl();
        if ((d.kind() != DeclKind.METHOD && d.kind() != DeclKind.CONSTRUCTOR)
                || d.params().isEmpty()
                || program.hasMethodRef(d.key())
                || !program.ownsSignature(entry)) {
            return List.of();
        }
        var calls = program.callsByTarget.getOrDefault(d.key(), List.of());
        var hasProductionCall = calls.stream()
                .anyMatch(call ->
                        program.isProductionFile(call.file()) && !d.key().equals(call.fromDeclKey()));
        return hasProductionCall ? calls : List.of();
    }

    // A parameter that only passes on one already found constant is constant too: repeat until nothing changes.
    private static Map<String, String> findConstants(List<Candidate> candidates) {
        var constants = new TreeMap<String, String>();
        int before;
        do {
            before = constants.size();
            for (var candidate : candidates) {
                var d = candidate.entry().decl();
                for (var param : d.params()) {
                    var isVarargs = param.type().rawText().endsWith("...");
                    var value = isVarargs ? null : valueAtEveryCall(candidate, param.index(), constants);
                    if (value != null) {
                        constants.putIfAbsent(slot(d.key(), param.index()), value);
                    }
                }
            }
        } while (constants.size() > before);
        return constants;
    }

    private static @Nullable String valueAtEveryCall(Candidate candidate, int index, Map<String, String> constants) {
        var self = candidate.entry().decl().key();
        String common = null;
        for (var call : candidate.calls()) {
            var values = call.argValues();
            var arg = index < values.size() ? values.get(index) : ArgValue.OTHER;
            if (self.equals(call.fromDeclKey()) && arg.forwardedParam() == index) {
                continue; // a recursive call that passes the parameter on as it is adds no value
            }
            var value = arg.forwardedParam() >= 0 && call.fromDeclKey() != null
                    ? constants.get(slot(call.fromDeclKey(), arg.forwardedParam()))
                    : arg.constant();
            if (value == null || (common != null && !common.equals(value))) {
                return null;
            }
            common = value;
        }
        return common;
    }

    private static @Nullable BranchFact settledBranch(ParamFact param, String value) {
        var settles = switch (value) {
            case "true", "false" -> BranchKind.BOOLEAN;
            case "null" -> BranchKind.NULL;
            default -> value.indexOf('#') > 0 ? BranchKind.ENUM : BranchKind.EMPTY;
        };
        for (var branch : param.branches()) {
            if (branch.kind() == settles) {
                return branch;
            }
        }
        return null;
    }

    private static String slot(String declKey, int index) {
        return declKey + "@" + index;
    }

    /** {@code Mode.FAST} for an enum constant, and any other constant as it is written. */
    private static String shown(String value) {
        var hash = value.indexOf('#');
        return hash > 0 ? Program.simpleName(value.substring(0, hash)) + "." + value.substring(hash + 1) : value;
    }

    private static Finding.Item finding(
            Program program, Rules.Rule rule, Candidate candidate, ParamFact param, String value, BranchFact branch) {
        var d = candidate.entry().decl();
        var shownValue = shown(value);
        var tests = 0;
        for (var call : candidate.calls()) {
            if (!program.isProductionFile(call.file())) {
                tests++;
            }
        }
        var shown = Locations.ofPositions(
                candidate.calls().stream().map(CallFact::pos).toList(), MAX_SHOWN_CALLS);
        return Finding.Item.builder()
                .rule(rule)
                .key(d.key() + "#param:" + param.name())
                .message("parameter `" + param.name() + "` of `" + d.fqName() + "` is `" + shownValue
                        + "` at every call")
                .pos(param.pos())
                .evidence(List.of(
                        "checked " + (candidate.calls().size() - tests) + " production and " + tests
                                + " test call site(s), all pass `" + shownValue + "`: " + shown,
                        "`" + d.name() + "` branches on it at " + branch.pos().location()
                                + ", so the other side never runs"))
                .fix("remove `" + param.name()
                        + "` and the branch for any other value, or pass the value that branch was" + " written for")
                .legitIf(
                        "a caller outside this build passes another value — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

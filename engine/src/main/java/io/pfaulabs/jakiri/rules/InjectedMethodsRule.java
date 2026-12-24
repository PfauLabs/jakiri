package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.BoundMethodArg;
import io.pfaulabs.jakiri.semantic.Facts.CallFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Flags constructors where two or more function-typed parameters always receive bound methods
 * (or pure forwarding lambdas) of the same collaborator instance at every production call site.
 */
@UtilityClass
public final class InjectedMethodsRule {

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        Map<String, Set<String>> unitTransDeps = null;

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.CONSTRUCTOR
                    || d.isSynthetic()
                    || d.params().size() < 2) {
                continue;
            }
            var owner = d.ownerKey() != null ? program.declsByKey.get(d.ownerKey()) : null;
            if (owner == null || !isEligibleOwner(owner)) {
                continue;
            }
            if (program.hasMethodRef(d.key()) || program.isExternalApi(entry)) {
                continue;
            }
            var prodCalls = collectProductionCalls(program, d.key());
            if (prodCalls.isEmpty()) {
                continue;
            }
            var groups = findBoundReceiverGroups(prodCalls);
            if (groups.isEmpty()) {
                continue;
            }
            if (unitTransDeps == null) {
                unitTransDeps = computeUnitTransDeps(program.facts.units());
            }
            for (var group : groups) {
                findings.add(buildFinding(program, rule, entry, owner, group, prodCalls.size(), unitTransDeps));
            }
        }
        return findings;
    }

    private static boolean isEligibleOwner(DeclEntry owner) {
        var od = owner.decl();
        return od.kind() == DeclKind.CLASS && !od.isAbstract();
    }

    private static List<Map<Integer, BoundMethodArg>> collectProductionCalls(Program program, String ctorKey) {
        var calls = program.callsByTarget.getOrDefault(ctorKey, List.of());
        var prodCalls = new ArrayList<Map<Integer, BoundMethodArg>>();
        for (var c : calls) {
            if (!program.isProductionFile(c.file())) {
                continue;
            }
            if (c.boundMethodArgs().size() < 2) {
                return List.of();
            }
            prodCalls.add(indexByParam(c));
        }
        return List.copyOf(prodCalls);
    }

    private static Map<Integer, BoundMethodArg> indexByParam(CallFact call) {
        var map = new TreeMap<Integer, BoundMethodArg>();
        for (var b : call.boundMethodArgs()) {
            map.put(b.paramIndex(), b);
        }
        return map;
    }

    private record ReceiverGroup(String receiverTypeFq, List<Integer> paramIndices, Set<String> methodNames) {}

    private static List<ReceiverGroup> findBoundReceiverGroups(List<Map<Integer, BoundMethodArg>> prodCalls) {
        var first = prodCalls.getFirst();
        var bySignature = new TreeMap<String, List<Integer>>();
        var typeBySignature = new TreeMap<String, String>();
        var methodsByParam = new TreeMap<Integer, Set<String>>();

        for (var e : first.entrySet()) {
            var paramIdx = e.getKey();
            var baseArg = e.getValue();
            var receiverTypeFq = baseArg.receiverTypeFq();
            if (receiverTypeFq.startsWith("java.util.function.")) {
                continue;
            }
            var sig = new StringBuilder(receiverTypeFq);
            var methods = new TreeSet<String>();
            var matchesAll = true;
            for (var call : prodCalls) {
                var arg = call.get(paramIdx);
                if (arg == null || !receiverTypeFq.equals(arg.receiverTypeFq())) {
                    matchesAll = false;
                    break;
                }
                sig.append('\0').append(arg.receiverKey());
                methods.add(arg.methodName());
            }
            if (!matchesAll) {
                continue;
            }
            var sigKey = sig.toString();
            bySignature.computeIfAbsent(sigKey, k -> new ArrayList<>()).add(paramIdx);
            typeBySignature.put(sigKey, receiverTypeFq);
            methodsByParam.put(paramIdx, methods);
        }

        var groups = new ArrayList<ReceiverGroup>();
        for (var e : bySignature.entrySet()) {
            var indices = e.getValue();
            if (indices.size() < 2) {
                continue;
            }
            var methods = new TreeSet<String>();
            for (var idx : indices) {
                methods.addAll(methodsByParam.getOrDefault(idx, Set.of()));
            }
            var typeFq = typeBySignature.get(e.getKey());
            if (typeFq != null) {
                groups.add(new ReceiverGroup(typeFq, indices, methods));
            }
        }
        return groups;
    }

    private static Finding.Item buildFinding(
            Program program,
            Rules.Rule rule,
            DeclEntry ctorEntry,
            DeclEntry ownerEntry,
            ReceiverGroup group,
            int callSiteCount,
            Map<String, Set<String>> unitTransDeps) {
        var d = ctorEntry.decl();
        var paramNames = new ArrayList<String>(group.paramIndices().size());
        for (var idx : group.paramIndices()) {
            paramNames.add(idx < d.params().size() ? d.params().get(idx).name() : "arg" + idx);
        }
        var formattedParams = formatBacktickList(paramNames);
        var formattedMethods = formatBacktickList(new ArrayList<>(group.methodNames()));
        var simpleCollab = simpleName(group.receiverTypeFq());
        var ownerName = ownerEntry.decl().name();
        var collabEntry = program.declsByKey.get(group.receiverTypeFq());
        var accessible = collabEntry == null
                || isUnitAccessible(
                        ctorEntry.unit().unitId(), collabEntry.unit().unitId(), unitTransDeps);
        var siteWord = callSiteCount == 1 ? "1 production call site" : callSiteCount + " production call sites";

        var fix = accessible
                ? "inject `" + simpleCollab + "` directly into `" + ownerName + "` instead of passing "
                        + formattedParams + " as separate function parameters"
                : "extract a narrow interface in `" + ctorEntry.unit().projectPath() + "`, implement it on `"
                        + simpleCollab + "`, and inject it instead of passing " + formattedParams
                        + " as separate function parameters";

        var key = d.key() + "::" + group.receiverTypeFq() + "::" + String.join(",", paramNames);
        return Finding.Item.builder()
                .rule(rule)
                .key(key)
                .message("constructor `" + ownerName + "` injects " + paramNames.size() + " methods of `"
                        + group.receiverTypeFq() + "` as separate function parameters (" + formattedParams + ")")
                .pos(d.declPos())
                .evidence(List.of(
                        "parameters " + formattedParams + " receive methods of the same `" + group.receiverTypeFq()
                                + "` instance at all " + siteWord,
                        "bound methods: " + formattedMethods))
                .fix(fix)
                .legitIf("these function parameters represent independent behaviors that vary across callers — "
                        + "suppress with `" + rule.suppression() + "`")
                .build();
    }

    private static Map<String, Set<String>> computeUnitTransDeps(List<UnitFacts> units) {
        var direct = new TreeMap<String, List<String>>();
        for (var u : units) {
            direct.put(u.unitId(), u.dependencies());
        }
        var trans = new TreeMap<String, Set<String>>();
        for (var u : units) {
            var reachable = new TreeSet<String>();
            var queue = new ArrayDeque<>(u.dependencies());
            while (!queue.isEmpty()) {
                var dep = queue.poll();
                if (reachable.add(dep)) {
                    queue.addAll(direct.getOrDefault(dep, List.of()));
                }
            }
            trans.put(u.unitId(), reachable);
        }
        return trans;
    }

    private static boolean isUnitAccessible(
            String fromUnitId, String targetUnitId, Map<String, Set<String>> unitTransDeps) {
        return fromUnitId.equals(targetUnitId)
                || unitTransDeps.getOrDefault(fromUnitId, Set.of()).contains(targetUnitId);
    }

    private static String simpleName(String fqName) {
        var dot = fqName.lastIndexOf('.');
        return dot >= 0 ? fqName.substring(dot + 1) : fqName;
    }

    private static String formatBacktickList(List<String> items) {
        var out = new StringBuilder();
        for (var i = 0; i < items.size(); i++) {
            if (i > 0) out.append(", ");
            out.append('`').append(items.get(i)).append('`');
        }
        return out.toString();
    }
}

package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Reports internal interface members that classes implement but no code anywhere calls through the
 * interface contract. When no member of the interface is used through it, reports the interface itself.
 */
@UtilityClass
public final class UnusedContractMemberRule {
    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("unused-contract-member");
        var findings = new ArrayList<Finding.Item>();
        var usedThroughContractCache = new HashMap<String, Boolean>();
        var concreteImplsCache = new HashMap<String, Set<String>>();
        var ext = program.facts.externalRefs();

        for (var entry : program.prodDecls) {
            var iface = entry.decl();
            if (iface.kind() != DeclKind.INTERFACE) continue;
            if (!program.isLive(iface.key()) || program.isExternalApi(entry)) continue;
            if (program.mockedTypeFqNames.contains(iface.fqName())) continue;
            if (isSerializedInterface(entry)) continue;
            if (!ext.scannedOtherBytecode() && ext.otherLangIdentifiers().contains(iface.name())) continue;

            var impls = findConcreteImplementors(program, iface.fqName(), concreteImplsCache);
            if (impls.isEmpty()) continue;

            var checkableMembers = new ArrayList<DeclFact>();
            var unusedMembers = new ArrayList<DeclFact>();

            for (var mEntry : program.declsByOwner.getOrDefault(iface.key(), List.of())) {
                var m = mEntry.decl();
                if (m.kind() != DeclKind.METHOD || m.isStatic() || m.isSynthetic() || m.isGenerated()) continue;
                if (declaresUsedSuperMember(program, m, usedThroughContractCache)) continue;
                checkableMembers.add(m);
                if (!isUsedThroughContract(program, m.key(), usedThroughContractCache)) {
                    unusedMembers.add(m);
                }
            }

            if (checkableMembers.isEmpty() || unusedMembers.isEmpty()) continue;

            var implNames = impls.stream().limit(3).map(Program::simpleName).toList();
            var implList = String.join(", ", implNames) + (impls.size() > 3 ? " (and " + (impls.size() - 3) + " more)" : "");

            if (unusedMembers.size() == checkableMembers.size()) {
                findings.add(new Finding.Item(
                        rule,
                        iface.key(),
                        "no member of `" + iface.fqName() + "` is used through `" + iface.name() + "`",
                        iface.pos(),
                        List.of(
                                "implemented by " + implList + ", but no code (tests included) calls any of its "
                                        + checkableMembers.size() + " member(s) through `" + iface.name() + "`",
                                "`" + iface.name() + "` is internal and not part of a published API"
                        ),
                        "remove `" + iface.name() + "` and its `implements` clauses, or use the concrete types directly",
                        "external callers or reflection invoke members through `" + iface.name()
                                + "` — suppress with `" + rule.suppression() + "`",
                        null
                ));
            } else {
                for (var m : unusedMembers) {
                    findings.add(new Finding.Item(
                            rule,
                            m.key(),
                            "contract member `" + iface.name() + "." + m.name() + "` is never used through `" + iface.name() + "`",
                            m.pos(),
                            List.of(
                                    "implemented by " + implList + ", but no call site (tests included) invokes `"
                                            + m.name() + "` through `" + iface.name() + "`",
                                    "implementations may still call `" + m.name() + "` directly on concrete classes"
                            ),
                            "remove `" + m.name() + "` from `" + iface.name() + "` (keep it on concrete classes if still needed)",
                            "external callers or reflection depend on `" + m.name() + "` on `" + iface.name()
                                    + "` — suppress with `" + rule.suppression() + "`",
                            null
                    ));
                }
            }
        }

        return findings;
    }

    private static boolean isUsedThroughContract(
            Program program,
            String memberKey,
            Map<String, Boolean> cache
    ) {
        Boolean cached = cache.get(memberKey);
        if (cached != null) return cached;
        return isUsedThroughContractDfs(program, memberKey, new HashSet<>(), cache);
    }

    private static boolean isUsedThroughContractDfs(
            Program program,
            String memberKey,
            Set<String> visited,
            Map<String, Boolean> cache
    ) {
        Boolean cached = cache.get(memberKey);
        if (cached != null) return cached;
        if (!visited.add(memberKey)) return false;
        var bytecodeMethods = program.facts.externalRefs().bytecodeMethods();
        if (bytecodeMethods.contains(memberKey)) {
            cache.put(memberKey, true);
            return true;
        }
        for (var r : program.refsByTarget.getOrDefault(memberKey, List.of())) {
            var kind = r.kind();
            if (kind == RefKind.CALL || kind == RefKind.METHOD_REF) {
                cache.put(memberKey, true);
                return true;
            }
        }
        // Check sub-interfaces that redeclare this contract method
        for (var ovKey : program.overridesBySuperKey.getOrDefault(memberKey, Set.of())) {
            var ov = program.declsByKey.get(ovKey);
            if (ov != null && ov.decl().ownerKey() != null) {
                var owner = program.declsByKey.get(ov.decl().ownerKey());
                if (owner != null && owner.decl().kind() == DeclKind.INTERFACE
                        && isUsedThroughContractDfs(program, ovKey, visited, cache)) {
                    cache.put(memberKey, true);
                    return true;
                }
            }
        }
        // Check bytecode calls dispatched through sub-interfaces inheriting this method without redeclaring it
        if (!bytecodeMethods.isEmpty()) {
            var hash = memberKey.indexOf('#');
            if (hash > 0) {
                var ownerFq = memberKey.substring(0, hash);
                var sig = memberKey.substring(hash);
                for (var subFq : program.implementorsBySuperFq.getOrDefault(ownerFq, Set.of())) {
                    var sub = program.declsByKey.get(subFq);
                    if (sub != null && sub.decl().kind() == DeclKind.INTERFACE
                            && isUsedThroughContractDfs(program, subFq + sig, visited, cache)) {
                        cache.put(memberKey, true);
                        return true;
                    }
                }
            }
        }
        cache.put(memberKey, false);
        return false;
    }

    private static boolean declaresUsedSuperMember(
            Program program,
            DeclFact m,
            Map<String, Boolean> usedThroughContractCache
    ) {
        for (var supKey : m.overriddenKeys()) {
            // External super-interface method (e.g. AutoCloseable#close, Runnable#run)
            if (!program.declsByKey.containsKey(supKey)) {
                return true;
            }
            if (isUsedThroughContract(program, supKey, usedThroughContractCache)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> findConcreteImplementors(
            Program program,
            String ifaceFq,
            Map<String, Set<String>> implsCache
    ) {
        var cached = implsCache.get(ifaceFq);
        if (cached != null) return cached;
        var result = new TreeSet<String>();
        var visited = new HashSet<String>();
        collectImplementors(program, ifaceFq, visited, result, implsCache);
        implsCache.put(ifaceFq, result);
        return result;
    }

    private static void collectImplementors(
            Program program,
            String superFq,
            Set<String> visited,
            Set<String> out,
            Map<String, Set<String>> implsCache
    ) {
        if (!visited.add(superFq)) return;
        var cached = implsCache.get(superFq);
        if (cached != null) {
            out.addAll(cached);
            return;
        }
        for (var subFq : program.implementorsBySuperFq.getOrDefault(superFq, Set.of())) {
            var sub = program.declsByKey.get(subFq);
            if (sub == null) continue;
            if (sub.decl().kind() == DeclKind.INTERFACE) {
                collectImplementors(program, subFq, visited, out, implsCache);
            } else {
                out.add(subFq);
            }
        }
    }

    private static boolean isSerializedInterface(DeclEntry entry) {
        if (!entry.unit().hasReflectiveSerializer()) return false;
        for (var a : entry.decl().annotations()) {
            if (a.fqName().startsWith("com.fasterxml.jackson.") || a.fqName().startsWith("com.google.gson.")) {
                return true;
            }
        }
        return false;
    }
}

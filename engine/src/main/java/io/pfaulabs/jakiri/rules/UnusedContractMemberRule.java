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
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;

/**
 * Reports internal interface members that classes implement but no code anywhere calls through the
 * interface contract. When no member of the interface is used through it, reports the interface itself.
 */
@UtilityClass
public final class UnusedContractMemberRule {
    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        var solver = new Solver(program);

        for (var entry : program.prodDecls) {
            solver.checkInterface(rule, entry, findings);
        }
        return findings;
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Solver {
        private final Program program;
        private final Map<String, Boolean> usedThroughContractCache = new HashMap<>();
        private final Map<String, Set<String>> concreteImplsCache = new HashMap<>();

        void checkInterface(Rules.Rule rule, DeclEntry entry, List<Finding.Item> findings) {
            var iface = entry.decl();
            var ext = program.facts.externalRefs();
            if (iface.kind() != DeclKind.INTERFACE
                    || !program.isLive(iface.key())
                    || program.isExternalApi(entry)
                    || program.isMocked(iface.fqName())
                    || isSerializedInterface(entry)
                    || (!ext.scannedOtherBytecode()
                            && ext.otherLangIdentifiers().contains(iface.name()))) {
                return;
            }
            var impls = findConcreteImplementors(iface.fqName());
            if (impls.isEmpty()) {
                return;
            }

            var checkableMembers = new ArrayList<DeclFact>();
            var unusedMembers = new ArrayList<DeclFact>();
            for (var mEntry : program.declsByOwner.getOrDefault(iface.key(), List.of())) {
                var m = mEntry.decl();
                if (m.kind() != DeclKind.METHOD
                        || m.isStatic()
                        || m.isSynthetic()
                        || m.isGenerated()
                        || declaresUsedSuperMember(m)) {
                    continue;
                }
                checkableMembers.add(m);
                if (!isUsedThroughContract(m.key())) {
                    unusedMembers.add(m);
                }
            }
            if (checkableMembers.isEmpty() || unusedMembers.isEmpty()) {
                return;
            }

            var implNames = impls.stream().limit(3).map(Program::simpleName).toList();
            var implList =
                    String.join(", ", implNames) + (impls.size() > 3 ? " (and " + (impls.size() - 3) + " more)" : "");

            if (unusedMembers.size() == checkableMembers.size()) {
                findings.add(unusedInterfaceFinding(rule, iface, implList, checkableMembers.size()));
            } else {
                for (var m : unusedMembers) {
                    findings.add(unusedMemberFinding(rule, iface, m, implList));
                }
            }
        }

        private boolean isUsedThroughContract(String memberKey) {
            var cached = usedThroughContractCache.get(memberKey);
            if (cached != null) return cached;
            return isUsedThroughContractDfs(memberKey, new HashSet<>());
        }

        private boolean isUsedThroughContractDfs(String memberKey, Set<String> visited) {
            var cached = usedThroughContractCache.get(memberKey);
            if (cached != null) return cached;
            if (!visited.add(memberKey)) return false;
            var bytecodeMethods = program.facts.externalRefs().bytecodeMethods();
            if (bytecodeMethods.contains(memberKey)) {
                usedThroughContractCache.put(memberKey, true);
                return true;
            }
            for (var r : program.refsByTarget.getOrDefault(memberKey, List.of())) {
                var kind = r.kind();
                if (kind == RefKind.CALL || kind == RefKind.METHOD_REF) {
                    usedThroughContractCache.put(memberKey, true);
                    return true;
                }
            }
            // Check sub-interfaces that redeclare this contract method
            for (var ovKey : program.overridesBySuperKey.getOrDefault(memberKey, Set.of())) {
                var ov = program.declsByKey.get(ovKey);
                if (ov != null && ov.decl().ownerKey() != null) {
                    var owner = program.declsByKey.get(ov.decl().ownerKey());
                    if (owner != null
                            && owner.decl().kind() == DeclKind.INTERFACE
                            && isUsedThroughContractDfs(ovKey, visited)) {
                        usedThroughContractCache.put(memberKey, true);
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
                        if (sub != null
                                && sub.decl().kind() == DeclKind.INTERFACE
                                && isUsedThroughContractDfs(subFq + sig, visited)) {
                            usedThroughContractCache.put(memberKey, true);
                            return true;
                        }
                    }
                }
            }
            usedThroughContractCache.put(memberKey, false);
            return false;
        }

        private boolean declaresUsedSuperMember(DeclFact m) {
            for (var supKey : m.overriddenKeys()) {
                // External super-interface method (e.g. AutoCloseable#close, Runnable#run)
                if (!program.declsByKey.containsKey(supKey)) {
                    return true;
                }
                if (isUsedThroughContract(supKey)) {
                    return true;
                }
            }
            return false;
        }

        private Set<String> findConcreteImplementors(String ifaceFq) {
            var cached = concreteImplsCache.get(ifaceFq);
            if (cached != null) return cached;
            var result = new TreeSet<String>();
            collectImplementors(ifaceFq, new HashSet<>(), result);
            concreteImplsCache.put(ifaceFq, result);
            return result;
        }

        private void collectImplementors(String superFq, Set<String> visited, Set<String> out) {
            if (!visited.add(superFq)) return;
            var cached = concreteImplsCache.get(superFq);
            if (cached != null) {
                out.addAll(cached);
                return;
            }
            for (var subFq : program.implementorsBySuperFq.getOrDefault(superFq, Set.of())) {
                var sub = program.declsByKey.get(subFq);
                if (sub == null) continue;
                if (sub.decl().kind() == DeclKind.INTERFACE) {
                    collectImplementors(subFq, visited, out);
                } else {
                    out.add(subFq);
                }
            }
        }

        private boolean isSerializedInterface(DeclEntry entry) {
            return program.hasReflectiveSerializer(entry.unit())
                    && program.hasMatchingAnnotation(
                            entry.decl(), program.models.reflection().serializerTypeAnnotations());
        }
    }

    private static Finding.Item unusedInterfaceFinding(
            Rules.Rule rule, DeclFact iface, String implList, int memberCount) {
        return Finding.Item.builder()
                .rule(rule)
                .key(iface.key())
                .message("no member of `" + iface.fqName() + "` is used through `" + iface.name() + "`")
                .pos(iface.pos())
                .evidence(List.of(
                        "implemented by " + implList + ", but no code (tests included) calls any of its " + memberCount
                                + " member(s) through `" + iface.name() + "`",
                        "`" + iface.name() + "` is internal and not part of a published API"))
                .fix("remove `" + iface.name() + "` and its `implements` clauses, or use the concrete types directly")
                .legitIf("external callers or reflection invoke members through `" + iface.name()
                        + "` — suppress with `" + rule.suppression() + "`")
                .build();
    }

    private static Finding.Item unusedMemberFinding(Rules.Rule rule, DeclFact iface, DeclFact member, String implList) {
        return Finding.Item.builder()
                .rule(rule)
                .key(member.key())
                .message("contract member `" + iface.name() + "." + member.name() + "` is never used through `"
                        + iface.name() + "`")
                .pos(member.pos())
                .evidence(List.of(
                        "implemented by " + implList + ", but no call site (tests included) invokes `" + member.name()
                                + "` through `" + iface.name() + "`",
                        "implementations may still call `" + member.name() + "` directly on concrete classes"))
                .fix("remove `" + member.name() + "` from `" + iface.name()
                        + "` (keep it on concrete classes if still needed)")
                .legitIf("external callers or reflection depend on `" + member.name() + "` on `" + iface.name()
                        + "` — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

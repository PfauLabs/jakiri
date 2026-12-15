package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.DeclFact;
import io.github.onemorelint.jakiri.semantic.Facts.DeclKind;
import io.github.onemorelint.jakiri.semantic.Facts.RefKind;
import java.util.ArrayList;
import java.util.List;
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

        for (var entry : program.declsByKey.values()) {
            if (!program.isProductionDecl(entry)) continue;
            var iface = entry.decl();
            if (iface.kind() != DeclKind.INTERFACE) continue;
            if (!program.isLive(iface.key()) || program.isExternalApi(entry)) continue;
            if (program.mockedTypeFqNames.contains(iface.fqName())) continue;
            if (isSerializedInterface(entry)) continue;

            var impls = findConcreteImplementors(program, iface.fqName());
            if (impls.isEmpty()) continue;

            var checkableMembers = new ArrayList<DeclFact>();
            var unusedMembers = new ArrayList<DeclFact>();

            for (var mEntry : program.declsByOwner.getOrDefault(iface.key(), List.of())) {
                var m = mEntry.decl();
                if (m.kind() != DeclKind.METHOD || m.isStatic() || m.isSynthetic() || m.isGenerated()) continue;
                if (declaresUsedSuperMember(program, m)) continue;
                checkableMembers.add(m);
                if (!isUsedThroughContract(program, m.key(), new TreeSet<>())) {
                    unusedMembers.add(m);
                }
            }

            if (checkableMembers.isEmpty() || unusedMembers.isEmpty()) continue;

            var implNames = impls.stream().limit(3).map(UnusedContractMemberRule::simpleName).toList();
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

    private static boolean isUsedThroughContract(Program program, String memberKey, Set<String> visited) {
        if (!visited.add(memberKey)) return false;
        for (var re : program.refsByTarget.getOrDefault(memberKey, List.of())) {
            var kind = re.ref().kind();
            if (kind == RefKind.CALL || kind == RefKind.METHOD_REF) {
                return true;
            }
        }
        // Check sub-interfaces that redeclare this contract method
        for (var ovKey : program.overridesBySuperKey.getOrDefault(memberKey, Set.of())) {
            var ov = program.declsByKey.get(ovKey);
            if (ov != null && ov.decl().ownerKey() != null) {
                var owner = program.declsByKey.get(ov.decl().ownerKey());
                if (owner != null && owner.decl().kind() == DeclKind.INTERFACE
                        && isUsedThroughContract(program, ovKey, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean declaresUsedSuperMember(Program program, DeclFact m) {
        for (var supKey : m.overriddenKeys()) {
            // External super-interface method (e.g. AutoCloseable#close, Runnable#run)
            if (!program.declsByKey.containsKey(supKey)) {
                return true;
            }
            if (isUsedThroughContract(program, supKey, new TreeSet<>())) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> findConcreteImplementors(Program program, String ifaceFq) {
        var result = new TreeSet<String>();
        var visited = new TreeSet<String>();
        collectImplementors(program, ifaceFq, visited, result);
        return result;
    }

    private static void collectImplementors(Program program, String superFq, Set<String> visited, Set<String> out) {
        if (!visited.add(superFq)) return;
        for (var subFq : program.implementorsBySuperFq.getOrDefault(superFq, Set.of())) {
            var sub = program.declsByKey.get(subFq);
            if (sub == null) continue;
            if (sub.decl().kind() == DeclKind.INTERFACE) {
                collectImplementors(program, subFq, visited, out);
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

    private static String simpleName(String fq) {
        var dot = fq.lastIndexOf('.');
        return dot >= 0 ? fq.substring(dot + 1) : fq;
    }
}

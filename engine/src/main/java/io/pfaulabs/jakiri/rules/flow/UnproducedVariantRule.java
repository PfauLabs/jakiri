package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;

/**
 * Reports enum constants and classes that production code checks for ({@code case X}, {@code == X},
 * {@code instanceof X}, {@code catch (X e)}) and never produces: the handling reads like supported behavior and cannot
 * run. {@code unwired-code} counts the check as a use.
 */
@UtilityClass
public final class UnproducedVariantRule {
    private static final int MAX_SHOWN = 4;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var solver = new Solver(program, MaterializedTypes.find(program));
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (!solver.isCandidate(entry)) {
                continue;
            }
            var producers = solver.producers(d);
            var checks = solver.liveChecks(d);
            checks.removeIf(check -> producers.stream().anyMatch(p -> solver.startsWith(p, check)));
            if (checks.isEmpty()) {
                continue;
            }
            if (producers.stream().noneMatch(program::isLiveProduction)) {
                findings.add(finding(program, rule, d, checks, producers));
            }
        }
        return findings;
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Solver {
        private final Program program;
        private final Set<String> materialized;

        boolean isCandidate(DeclEntry entry) {
            var d = entry.decl();
            return switch (d.kind()) {
                case ENUM_CONSTANT -> isClosedEnumConstant(entry);
                case CLASS, RECORD -> !d.isAbstract() && isClosedType(entry) && subtypesAreClosed(d);
                default -> false;
            };
        }

        private boolean isClosedEnumConstant(DeclEntry entry) {
            var d = entry.decl();
            var owner = d.ownerKey() == null ? null : program.declsByKey.get(d.ownerKey());
            return owner != null
                    && isClosedType(owner)
                    && !program.isExternalApi(entry)
                    && !program.rootKeys.contains(d.key())
                    && !program.hasFrameworkBindingAnnotation(d)
                    && !program.facts.externalRefs().bytecodeFields().contains(d.key())
                    && !isEnumerated(owner.decl());
        }

        private boolean isClosedType(DeclEntry entry) {
            var d = entry.decl();
            return program.isLive(d.key())
                    && !program.isExternalApi(entry)
                    && !program.rootKeys.contains(d.key())
                    && !materialized.contains(d.key())
                    && !program.facts.externalRefs().bytecodeTypes().contains(d.fqName());
        }

        private boolean subtypesAreClosed(DeclFact type) {
            for (var sub : subtypes(type.key())) {
                var entry = program.declsByKey.get(sub);
                if (entry == null || (!entry.unit().isTest() && program.isLive(sub) && !isClosedType(entry))) {
                    return false;
                }
            }
            return true;
        }

        /** {@code values()} and {@code valueOf()} produce every constant. */
        private boolean isEnumerated(DeclFact enumDecl) {
            for (var member : List.of("#values()", "#valueOf(java.lang.String)")) {
                for (var ref : program.refsByTarget.getOrDefault(enumDecl.key() + member, List.of())) {
                    if (program.isProductionFile(ref.pos().file())) {
                        return true;
                    }
                }
            }
            return false;
        }

        List<RefFact> liveChecks(DeclFact d) {
            var checks = new ArrayList<RefFact>();
            for (var ref : program.refsByTarget.getOrDefault(d.key(), List.of())) {
                // `equals` compares with the class it belongs to, written by hand or by Lombok
                if (ref.kind() == RefKind.MATCH
                        && program.isLiveProduction(ref)
                        && !program.isGeneratedRef(ref)
                        && !(d.key() + "#equals(java.lang.Object)").equals(ref.fromDeclKey())) {
                    checks.add(ref);
                }
            }
            return checks;
        }

        /** Every object that makes the check starts out with the value, so the check holds whenever it runs. */
        boolean startsWith(RefFact producer, RefFact check) {
            var from = producer.fromDeclKey() == null ? null : program.declsByKey.get(producer.fromDeclKey());
            var checker = check.fromDeclKey() == null ? null : program.declsByKey.get(check.fromDeclKey());
            return from != null
                    && checker != null
                    && (from.decl().kind() == DeclKind.CONSTRUCTOR
                            || from.decl().kind() == DeclKind.FIELD)
                    && from.decl().ownerKey() != null
                    && from.decl().ownerKey().equals(checker.decl().ownerKey());
        }

        /** An enum constant is produced by any mention that is not a check, a class by a constructor of its subtree. */
        List<RefFact> producers(DeclFact d) {
            var producers = new ArrayList<RefFact>();
            if (d.kind() == DeclKind.ENUM_CONSTANT) {
                for (var ref : program.refsByTarget.getOrDefault(d.key(), List.of())) {
                    if (ref.kind() != RefKind.MATCH) {
                        producers.add(ref);
                    }
                }
                return producers;
            }
            var types = subtypes(d.key());
            types.add(d.key());
            for (var type : types) {
                producers.addAll(program.constructionsOf(type));
                for (var ref : program.refsByTarget.getOrDefault(type, List.of())) {
                    if (ref.kind() == RefKind.ANONYMOUS_IMPL) {
                        producers.add(ref);
                    }
                }
            }
            return producers;
        }

        private Set<String> subtypes(String typeKey) {
            var found = new TreeSet<String>();
            var queue = new ArrayDeque<String>();
            queue.add(typeKey);
            while (!queue.isEmpty()) {
                for (var sub : program.implementorsBySuperFq.getOrDefault(queue.remove(), Set.of())) {
                    if (!sub.startsWith("<anonymous>@") && found.add(sub)) {
                        queue.add(sub);
                    }
                }
            }
            return found;
        }
    }

    private static Finding.Item finding(
            Program program, Rules.Rule rule, DeclFact d, List<RefFact> checks, List<RefFact> producers) {
        var name = d.kind() == DeclKind.ENUM_CONSTANT && d.ownerFqName() != null
                ? Program.simpleName(d.ownerFqName()) + "." + d.name()
                : d.name();
        String produced;
        if (producers.isEmpty()) {
            produced = "nothing produces `" + name + "`, tests included";
        } else if (producers.stream()
                .noneMatch(r -> program.isProductionFile(r.pos().file()))) {
            produced = "only tests produce `" + name + "`: " + Locations.of(producers, MAX_SHOWN);
        } else {
            produced = "only tests and dead code produce `" + name + "`: " + Locations.of(producers, MAX_SHOWN);
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(d.key())
                .message("production code checks for `" + name + "` but never produces it")
                .pos(d.pos())
                .evidence(List.of(
                        checks.size() + " check(s) that cannot succeed: " + Locations.of(checks, MAX_SHOWN), produced))
                .fix("produce `" + name
                        + "` where it was meant to come from, or remove it with the branches that handle" + " it")
                .legitIf("code jakiri cannot see produces it (reflection, a deserializer, another build) — suppress"
                        + " with `" + rule.suppression() + "`")
                .build();
    }
}

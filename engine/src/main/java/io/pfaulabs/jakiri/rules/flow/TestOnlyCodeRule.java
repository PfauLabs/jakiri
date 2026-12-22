package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Reports production classes and methods that only tests use: written and tested, never wired in. {@code unwired-code}
 * takes tests for entry points, so to it such code is alive.
 */
@UtilityClass
public final class TestOnlyCodeRule {
    private static final int MAX_SHOWN = 3;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var unitsInUse = findUnitsInUse(program);
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (program.isTestSupport(entry.unit())
                    || !unitsInUse.contains(entry.unit().unitId())
                    || !isCandidate(program, entry)) {
                continue;
            }
            var uses = testUses(program, d);
            if (!uses.isEmpty()) {
                findings.add(finding(program, rule, d, uses));
            }
        }
        return findings;
    }

    private static boolean isCandidate(Program program, DeclEntry entry) {
        var d = entry.decl();
        if (!program.isLive(d.key()) || program.isProductionLive(d.key()) || isTestHook(program, d)) {
            return false;
        }
        var owner = d.ownerKey() == null ? null : program.declsByKey.get(d.ownerKey());
        if (owner != null && !program.isProductionLive(owner.decl().key())) {
            return false; // reported as a whole with its class
        }
        return switch (d.kind()) {
            case CLASS, INTERFACE, ENUM, RECORD -> true;
            case METHOD ->
                d.visibility() != Visibility.PACKAGE // a seam opened for the tests of its package
                        && !d.isOverride()
                        && !d.isAbstract()
                        && !program.isInheritedOverride(d.key())
                        && !Program.isPublicBeanAccessor(d)
                        && !Program.isStandardObjectOrSerializationMethod(d)
                        && !isPlainAccessor(program, d);
            default -> false;
        };
    }

    /** {@code name()} or {@code withName(x)} next to a field {@code name} says little about missing wiring. */
    private static boolean isPlainAccessor(Program program, DeclFact method) {
        var structure = method.ownerKey() == null ? null : program.classStructuresByKey.get(method.ownerKey());
        if (structure == null) {
            return false;
        }
        for (var accessor : structure.accessors()) {
            if (accessor.methodName().equals(method.name())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTestHook(Program program, DeclFact d) {
        for (var cur = d; ; ) {
            var name = cur.name().toLowerCase(Locale.ROOT);
            if (name.contains("fortest")
                    || name.contains("intest")
                    || name.startsWith("test")
                    || name.endsWith("test")
                    || name.endsWith("tests")
                    || name.contains("mock")
                    || name.contains("fake")
                    || cur.isDocumentedTestSeam()
                    || cur.annotations().stream().anyMatch(a -> a.simpleName().contains("Test"))) {
                return true;
            }
            var owner = cur.ownerKey() == null ? null : program.declsByKey.get(cur.ownerKey());
            if (owner == null) {
                return false;
            }
            cur = owner.decl();
        }
    }

    private static List<RefFact> testUses(Program program, DeclFact d) {
        var uses = new ArrayList<RefFact>();
        for (var ref : program.refsByTarget.getOrDefault(d.key(), List.of())) {
            var from = ref.fromDeclKey() == null ? null : program.declsByKey.get(ref.fromDeclKey());
            if (from != null && from.unit().isTest()) {
                uses.add(ref);
            }
        }
        return uses;
    }

    /**
     * Units whose users are in the build: one with an entry point of its own, or one that another project ships. Any
     * other, such as a folder of samples or a library that is not published yet, has its users elsewhere.
     */
    private static Set<String> findUnitsInUse(Program program) {
        var inUse = new TreeSet<String>();
        for (var unit : program.facts.units()) {
            if (!unit.isTest()) {
                inUse.addAll(unit.dependencies());
            }
        }
        for (var entry : program.prodDecls) {
            if (isEntryPoint(program, entry.decl())) {
                inUse.add(entry.unit().unitId());
            }
        }
        for (var unit : program.facts.units()) {
            if (unit.isLibrary()) {
                inUse.add(unit.unitId());
            }
        }
        return inUse;
    }

    private static boolean isEntryPoint(Program program, DeclFact d) {
        if (d.body() != null && d.body().isMainMethod()) {
            return true;
        }
        var facts = program.facts;
        return Program.isTypeDecl(d.kind())
                && (facts.mainClasses().contains(d.fqName())
                        || facts.manifestClasses().contains(d.fqName())
                        || facts.externalRefs().serviceProviders().contains(d.fqName())
                        || facts.externalRefs().resourceFqNames().contains(d.fqName())
                        || program.hasMatchingAnnotation(
                                d, program.models.roots().entryAnnotations()));
    }

    private static boolean isInside(RefFact ref, DeclFact d) {
        var from = ref.fromDeclKey();
        return from != null
                && (from.equals(d.key()) || from.startsWith(d.key() + "#") || from.startsWith(d.key() + "."));
    }

    private static Finding.Item finding(Program program, Rules.Rule rule, DeclFact d, List<RefFact> uses) {
        var isMethod = d.kind() == DeclKind.METHOD;
        // Somebody who searches for the name finds these callers first, so say why they do not count.
        var idle = program.refsByTarget.getOrDefault(d.key(), List.of()).stream()
                .filter(r -> program.isProductionFile(r.pos().file()) && !isInside(r, d))
                .toList();
        return Finding.Item.builder()
                .rule(rule)
                .key(d.key())
                .message((isMethod ? "method `" : "type `") + d.fqName() + "` is used only by tests")
                .pos(d.pos())
                .evidence(List.of(
                        uses.size() + " reference(s) from tests: " + Locations.of(uses, MAX_SHOWN),
                        idle.isEmpty()
                                ? "production code does not mention it"
                                : "production code mentions it only where nothing runs: "
                                        + Locations.of(idle, MAX_SHOWN)))
                .fix("call `" + d.name()
                        + "` from the production code it was written for, or delete it together with its" + " tests")
                .legitIf("it is a deliberate test hook, or something jakiri cannot see calls it — suppress with `"
                        + rule.suppression() + "`")
                .build();
    }
}

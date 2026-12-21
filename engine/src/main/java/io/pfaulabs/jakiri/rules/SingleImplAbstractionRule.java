package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports internal interfaces and abstract classes with only a single implementation across the
 * entire build (including tests). Stays silent on published APIs, mocked types, proxy interfaces,
 * sealed hierarchies, and framework-annotated abstractions.
 */
@UtilityClass
public final class SingleImplAbstractionRule {

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            if (!isCandidateAbstraction(program, entry)) {
                continue;
            }
            var soleImplFq = findReportableSoleImpl(program, entry);
            if (soleImplFq == null) {
                continue;
            }
            var d = entry.decl();
            var kindLabel = d.kind() == DeclKind.INTERFACE ? "interface" : "abstract class";
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key())
                    .message(kindLabel + " `" + d.fqName() + "` has only one implementation (`" + soleImplFq + "`)")
                    .pos(d.pos())
                    .evidence(List.of(
                            "sole implementation across all modules and tests: `" + soleImplFq + "`",
                            "not part of a published API and not mocked in tests"))
                    .fix("inline `" + d.name() + "` into `" + Program.simpleName(soleImplFq)
                            + "` and depend on the concrete class directly")
                    .legitIf(
                            "this seam exists for an external plugin, JDK dynamic proxy, or planned second implementation — suppress with `"
                                    + rule.suppression() + "`")
                    .build());
        }
        return findings;
    }

    private static boolean isCandidateAbstraction(Program program, DeclEntry entry) {
        var d = entry.decl();
        if (d.kind() != DeclKind.INTERFACE && !(d.kind() == DeclKind.CLASS && d.isAbstract())) {
            return false;
        }
        if (d.isSealed()) {
            return false;
        }
        return program.isLive(d.key())
                && !program.isExternalApi(entry)
                && !(d.kind() == DeclKind.INTERFACE && isFunctionalOrLambdaUsed(program, d))
                && !program.isMocked(d.fqName())
                && !hasFrameworkAbstractionAnnotation(program, d)
                && !program.facts.externalRefs().serviceProviders().contains(d.fqName())
                && !program.facts.externalRefs().resourceFqNames().contains(d.fqName())
                && !extendsExternalFrameworkInterface(program, d);
    }

    private static @Nullable String findReportableSoleImpl(Program program, DeclEntry entry) {
        var d = entry.decl();
        var impls = program.implementorsBySuperFq.getOrDefault(d.fqName(), Set.of());
        if (impls.size() != 1) {
            return null;
        }
        var soleImplFq = impls.iterator().next();
        if (soleImplFq.startsWith("<anonymous>@")) {
            return null;
        }
        var implEntry = program.declsByKey.get(soleImplFq);
        // Skip abstract/interface partial hierarchies, generated impls, or cross-module dependency-inversion ports
        if (implEntry != null
                && (implEntry.decl().isAbstract()
                        || implEntry.decl().isGenerated()
                        || implEntry.decl().kind() == DeclKind.INTERFACE
                        || !implEntry.unit().projectPath().equals(entry.unit().projectPath()))) {
            return null;
        }
        // Skip non-Java sibling bytecode implementations (cannot inline into Kotlin/Groovy/Scala)
        if (implEntry == null
                && program.facts
                        .externalRefs()
                        .bytecodeImplementorsBySuperFq()
                        .getOrDefault(d.fqName(), Set.of())
                        .contains(soleImplFq)) {
            return null;
        }
        if (isCacheLinePaddingHierarchy(program, d, soleImplFq)) {
            return null;
        }
        return soleImplFq;
    }

    private static boolean isCacheLinePaddingHierarchy(Program program, DeclFact d, String soleImplFq) {
        if (d.kind() != DeclKind.CLASS) {
            return false;
        }
        if (hasCacheLinePaddingFields(program, d.key()) || hasCacheLinePaddingFields(program, soleImplFq)) {
            return true;
        }
        for (var sup : d.supertypes()) {
            if (hasCacheLinePaddingFields(program, sup)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCacheLinePaddingFields(Program program, String typeKey) {
        var count = 0;
        for (var member : program.declsByOwner.getOrDefault(typeKey, List.of())) {
            var md = member.decl();
            if (md.kind() == DeclKind.FIELD
                    && !md.isStatic()
                    && md.fieldType() != null
                    && md.fieldType().isPrimitive()
                    && isPaddingFieldName(md.name())
                    && ++count >= 4) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPaddingFieldName(String name) {
        var len = name.length();
        int digitsStart;
        if (name.startsWith("padding")) {
            digitsStart = 7;
        } else if (name.startsWith("pad")) {
            digitsStart = 3;
        } else if (len >= 2 && (name.charAt(0) == 'p' || name.charAt(0) == 'b' || name.charAt(0) == 'l')) {
            digitsStart = 1;
        } else {
            return false;
        }
        for (var i = digitsStart; i < len; i++) {
            var c = name.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static boolean isFunctionalOrLambdaUsed(Program program, DeclFact d) {
        for (var a : d.annotations()) {
            if (a.simpleName().equals("FunctionalInterface")) {
                return true;
            }
        }
        // Check if interface has exactly 1 abstract method and is referenced as a type (possible lambda target)
        var abstractMethods = 0;
        for (var m : program.declsByOwner.getOrDefault(d.key(), List.of())) {
            if (m.decl().kind() == DeclKind.METHOD && m.decl().isAbstract()) {
                abstractMethods++;
            }
        }
        return abstractMethods == 1 && d.supertypes().isEmpty();
    }

    private static boolean hasFrameworkAbstractionAnnotation(Program program, DeclFact d) {
        return program.hasMatchingAnnotation(d, program.models.roots().entryAnnotations())
                || program.hasMatchingAnnotation(d, program.models.roots().instantiatedAnnotations())
                || program.hasMatchingAnnotation(d, program.models.reflection().serializerTypeAnnotations())
                || program.hasMatchingAnnotation(d, program.models.boilerplate().entityAnnotations())
                || program.hasMatchingAnnotation(d, program.models.boilerplate().beanAnnotations());
    }

    private static boolean extendsExternalFrameworkInterface(Program program, DeclFact d) {
        for (var sup : d.supertypes()) {
            if (!program.declsByKey.containsKey(sup)) {
                return true;
            }
        }
        return false;
    }
}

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

/**
 * Reports internal interfaces and abstract classes with only a single implementation across the
 * entire build (including tests). Stays silent on published APIs, mocked types, proxy interfaces,
 * sealed hierarchies, and framework-annotated abstractions.
 */
@UtilityClass
public final class SingleImplAbstractionRule {

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("single-impl-abstraction");
        List<Finding.Item> findings = new ArrayList<>();

        for (DeclEntry entry : program.declsByKey.values()) {
            if (!program.isProductionDecl(entry)) {
                continue;
            }
            DeclFact d = entry.decl();
            if (d.kind() != DeclKind.INTERFACE && !(d.kind() == DeclKind.CLASS && d.isAbstract())) {
                continue;
            }
            if (!program.isLive(d.key())) {
                continue; // Unwired dead interfaces are handled by unwired-code
            }
            if (program.isExternalApi(entry)) {
                continue;
            }
            // Skip functional interfaces used via lambdas/method references
            if (d.kind() == DeclKind.INTERFACE && isFunctionalOrLambdaUsed(program, d)) {
                continue;
            }
            // Skip if mocked in tests or used with Proxy.newProxyInstance
            if (program.mockedTypeFqNames.contains(d.fqName())) {
                continue;
            }
            // Skip if framework-annotated (e.g., FeignClient, Mapper, Repository, Entity)
            if (hasNonInertAnnotation(d)) {
                continue;
            }
            // Skip if named in ServiceLoader / resources / JPMS provides
            if (program.facts.externalRefs().serviceProviders().contains(d.fqName())
                    || program.facts.externalRefs().resourceFqNames().contains(d.fqName())) {
                continue;
            }
            // Skip interfaces extending external framework proxy interfaces (e.g. Spring Data Repository)
            if (extendsExternalFrameworkInterface(program, d)) {
                continue;
            }

            Set<String> impls = program.implementorsBySuperFq.getOrDefault(d.fqName(), Set.of());
            if (impls.size() != 1) {
                continue;
            }
            String soleImplFq = impls.iterator().next();
            DeclEntry implEntry = program.declsByKey.get(soleImplFq);
            // If sole implementor is itself abstract or an interface, skip (partial hierarchy)
            if (implEntry != null && (implEntry.decl().isAbstract() || implEntry.decl().kind() == DeclKind.INTERFACE)) {
                continue;
            }
            // Skip if sole implementation is in a different module acting as a dependency-inversion port
            if (implEntry != null && !implEntry.unit().projectPath().equals(entry.unit().projectPath())) {
                continue;
            }
            // Skip if sole implementation comes from non-Java sibling bytecode (cannot inline into Kotlin/Groovy/Scala)
            if (implEntry == null && program.facts.externalRefs().bytecodeImplementorsBySuperFq()
                    .getOrDefault(d.fqName(), Set.of()).contains(soleImplFq)) {
                continue;
            }

            String kindLabel = d.kind() == DeclKind.INTERFACE ? "interface" : "abstract class";
            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    kindLabel + " `" + d.fqName() + "` has only one implementation (`" + soleImplFq + "`)",
                    d.pos(),
                    List.of(
                            "sole implementation across all modules and tests: `" + soleImplFq + "`",
                            "not part of a published API and not mocked in tests"
                    ),
                    "inline `" + d.name() + "` into `" + Program.simpleName(soleImplFq) + "` and depend on the concrete class directly",
                    "this seam exists for an external plugin, JDK dynamic proxy, or planned second implementation — suppress with `"
                            + rule.suppression() + "`",
                    null
            ));
        }

        return findings;
    }

    private static boolean isFunctionalOrLambdaUsed(Program program, DeclFact d) {
        for (var a : d.annotations()) {
            if (a.simpleName().equals("FunctionalInterface")) {
                return true;
            }
        }
        // Check if interface has exactly 1 abstract method and is referenced as a type (possible lambda target)
        int abstractMethods = 0;
        for (DeclEntry m : program.declsByOwner.getOrDefault(d.key(), List.of())) {
            if (m.decl().kind() == DeclKind.METHOD && m.decl().isAbstract()) {
                abstractMethods++;
            }
        }
        return abstractMethods == 1 && d.supertypes().isEmpty();
    }

    private static boolean hasNonInertAnnotation(DeclFact d) {
        for (var a : d.annotations()) {
            String s = a.simpleName();
            if (!s.equals("Deprecated") && !s.equals("SuppressWarnings") && !s.equals("Nullable") && !s.equals("NonNull")) {
                return true;
            }
        }
        return false;
    }

    private static boolean extendsExternalFrameworkInterface(Program program, DeclFact d) {
        for (String sup : d.supertypes()) {
            if (!program.declsByKey.containsKey(sup)) {
                return true;
            }
        }
        return false;
    }
}

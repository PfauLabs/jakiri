package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.DeclFact;
import io.github.onemorelint.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;

/**
 * Reports declarations and dead clusters unreachable from any entry point, test, framework root,
 * reflection/resource reference, or published API.
 */
public final class UnwiredCodeRule {
    private UnwiredCodeRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("unwired-code");
        List<Finding.Item> findings = new ArrayList<>();

        for (DeclEntry entry : program.declsByKey.values()) {
            if (!program.isProductionDecl(entry)) {
                continue;
            }
            DeclFact d = entry.decl();
            if (program.isLive(d.key())) {
                continue;
            }
            // Don't report members whose enclosing type is already dead (reported once on the type).
            if (d.ownerKey() != null && program.declsByKey.containsKey(d.ownerKey()) && !program.isLive(d.ownerKey())) {
                continue;
            }
            // Skip record components (covered by owner record) and synthetic constructors
            if (d.kind() == DeclKind.RECORD_COMPONENT) {
                continue;
            }
            // Skip constructors when a utility class intentionally hides its private no-arg constructor
            if (d.kind() == DeclKind.CONSTRUCTOR
                    && d.visibility() == io.github.onemorelint.jakiri.semantic.Facts.Visibility.PRIVATE
                    && d.params().isEmpty()) {
                continue;
            }
            // Skip enum constants if the enum uses values()/valueOf() dynamically
            if (d.kind() == DeclKind.ENUM_CONSTANT && enumUsesDynamicLookup(program, d.ownerKey())) {
                continue;
            }
            // Skip serialVersionUID fields on Serializable classes
            if (d.kind() == DeclKind.FIELD && d.name().equals("serialVersionUID") && d.isStatic() && d.isFinal()) {
                continue;
            }

            List<String> evidence = new ArrayList<>();
            evidence.add("no path from any entry point, test, framework root, or published API reaches `" + d.fqName() + "`");
            List<Program.RefEntry> incoming = program.refsByTarget.getOrDefault(d.key(), List.of());
            if (incoming.isEmpty()) {
                evidence.add("0 references anywhere in the build");
            } else {
                evidence.add("only referenced by other unreachable declarations (" + incoming.size() + " dead reference(s))");
            }

            String kindLabel = d.kind().name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
            Finding.Autofix autofix = (d.kind() != DeclKind.ENUM_CONSTANT)
                    ? new Finding.DeleteDecls(List.of(d.key()))
                    : null;

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "unreachable " + kindLabel + " `" + d.fqName() + "`",
                    d.pos(),
                    evidence,
                    "delete `" + d.name() + "` or wire it from a live caller",
                    "called via reflection, DI container, or external consumer not visible in this Gradle build — suppress with `"
                            + rule.suppression() + "`",
                    autofix
            ));
        }

        return findings;
    }

    private static boolean enumUsesDynamicLookup(Program program, String enumKey) {
        if (enumKey == null) return false;
        if (!program.refsByTarget.getOrDefault(enumKey + "#values()", List.of()).isEmpty()) return true;
        return !program.refsByTarget.getOrDefault(enumKey + "#valueOf(java.lang.String)", List.of()).isEmpty();
    }
}

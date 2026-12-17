package io.pfaulabs.jakiri.rules;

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
import lombok.experimental.UtilityClass;

/**
 * Reports declarations and dead clusters unreachable from any entry point, test, framework root,
 * reflection/resource reference, or published API.
 */
@UtilityClass
public final class UnwiredCodeRule {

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
            // Skip constructors when a utility class intentionally hides its private no-arg constructor
            if (d.kind() == DeclKind.CONSTRUCTOR
                    && d.visibility() == Visibility.PRIVATE
                    && d.params().isEmpty()) {
                continue;
            }
            // Skip serialVersionUID fields on Serializable classes
            if (d.kind() == DeclKind.FIELD && d.name().equals("serialVersionUID") && d.isStatic() && d.isFinal()) {
                continue;
            }

            List<String> evidence = new ArrayList<>();
            evidence.add("no path from any entry point, test, framework root, or published API reaches `" + d.fqName() + "`");
            List<RefFact> incoming = program.refsByTarget.getOrDefault(d.key(), List.of());
            if (incoming.isEmpty()) {
                evidence.add("0 references anywhere in the build");
            } else {
                evidence.add("only referenced by other unreachable declarations (" + incoming.size() + " dead reference(s))");
            }

            String kindLabel = d.kind().name().toLowerCase(Locale.ROOT).replace('_', ' ');
            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "unreachable " + kindLabel + " `" + d.fqName() + "`",
                    d.pos(),
                    evidence,
                    "delete `" + d.name() + "` or wire it from a live caller",
                    legitIf(program, d, rule),
                    new Finding.DeleteDecl(d.key())
            ));
        }

        return findings;
    }

    private static String legitIf(Program program, DeclFact d, Rules.Rule rule) {
        var customAnnos = program.customAnnotations(d);
        if (!customAnnos.isEmpty()) {
            var quoted = String.join(", ", customAnnos.stream().map(a -> "\"" + a + "\"").toList());
            var key = Program.isTypeDecl(d.kind()) ? "entry_annotations" : "binding_annotations";
            return "invoked by a custom framework annotation (" + quoted + ") — add it to `[models.roots] "
                    + key + "` in `jakiri.toml`, or suppress with `" + rule.suppression() + "`";
        }
        return "called via reflection, DI container, or external consumer not visible in this Gradle build — suppress with `"
                + rule.suppression() + "`";
    }
}

package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/// Reports many-to-many relations that delete the other side along with an entity, although others still use it.
@UtilityClass
public final class CascadeToSharedRule {
    private static final Pattern REMOVES = Pattern.compile("cascade\\s*=.*\\b(?:ALL|REMOVE)\\b.*", Pattern.DOTALL);

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            if (entry.decl().annotations().stream().anyMatch(CascadeToSharedRule::removesShared)) {
                findings.add(finding(rule, entry.decl()));
            }
        }
        return findings;
    }

    private static boolean removesShared(AnnotationFact annotation) {
        return annotation.simpleName().equals("ManyToMany")
                && annotation.fqName().contains(".persistence.")
                && annotation.settings().stream()
                        .anyMatch(s -> REMOVES.matcher(s).matches());
    }

    private static Finding.Item finding(Rules.Rule rule, DeclFact field) {
        var owner = Program.simpleName(field.ownerFqName() == null ? "" : field.ownerFqName());
        return Finding.Item.builder()
                .rule(rule)
                .key(field.key())
                .message("deleting one `" + owner + "` also deletes everything in `" + field.name()
                        + "`, which others may still use")
                .pos(field.pos())
                .evidence(List.of(
                        "in a many-to-many relation, other `" + owner + "` objects can have the same elements",
                        "`cascade` goes on to them when the `" + owner + "` is deleted"))
                .fix("cascade only what you need: `cascade = {CascadeType.PERSIST, CascadeType.MERGE}`")
                .autofix(Finding.Rewrite.of(
                        field.declPos(),
                        "(?<=cascade)\\s*=\\s*(?:\\{[^}]*}|CascadeType\\.\\w+)",
                        " = {CascadeType.PERSIST, CascadeType.MERGE}"))
                .legitIf("no two objects ever share an element — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.bugs.JsonTypes;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports entities that point at each other, so that writing one as JSON or as text never ends.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class EndlessRelationRule {
    /// Annotations that stop Jackson from going round in circles.
    private static final Set<String> STOPS = Set.of(
            "JsonIgnoreProperties",
            "JsonIdentityInfo",
            "JsonManagedReference",
            "JsonSerialize",
            "JsonView",
            "JsonFilter");

    private final Program program;
    private final Rules.Rule rule;
    private final JsonTypes json;

    /// Two entities with a field each that holds the other.
    private record Circle(DeclFact one, DeclFact toOther, DeclFact other, DeclFact back) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new EndlessRelationRule(program, rule, new JsonTypes(program));
        var sent = check.sent();
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            var circle = check.circle(entry.decl());
            if (circle == null) {
                continue;
            }
            var handler = sent.getOrDefault(
                    circle.one().key(), sent.get(circle.other().key()));
            if (handler != null && check.isWritten(circle)) {
                findings.add(check.finding(
                        circle,
                        "is sent as JSON and never ends",
                        "the handler `" + handler.name() + "` returns them ("
                                + handler.pos().location() + ")",
                        "return a class of its own for the answer, or put `@JsonIgnore` on one of the two"));
            } else if (check.isInText(circle.one(), circle.toOther())
                    && check.isInText(circle.other(), circle.back())) {
                findings.add(check.finding(
                        circle,
                        "makes `toString()` and `hashCode()` call each other until the stack overflows",
                        "Lombok puts all fields of both classes into these methods",
                        "put `@ToString.Exclude` and `@EqualsAndHashCode.Exclude` on one of the two"));
            }
        }
        return findings;
    }

    /// The entities that handlers return, or that these contain, with one of the handlers.
    private Map<String, DeclFact> sent() {
        var result = new TreeMap<String, DeclFact>();
        for (var response : json.responses()) {
            var pending = new ArrayDeque<DeclFact>(List.of(response.type()));
            while (!pending.isEmpty()) {
                var type = pending.remove();
                if (result.putIfAbsent(type.key(), response.handler()) == null) {
                    for (var member : program.declsByOwner.getOrDefault(type.key(), List.of())) {
                        if (isField(member.decl()) && json.isWritten(type, member.decl()) && !stops(member.decl())) {
                            pending.addAll(json.typesIn(member.decl().fieldType()));
                        }
                    }
                }
            }
        }
        return result;
    }

    private static boolean isField(DeclFact member) {
        return (member.kind() == DeclKind.FIELD || member.kind() == DeclKind.RECORD_COMPONENT) && !member.isStatic();
    }

    /// The two sides of a relation with `mappedBy`, or null.
    private @Nullable Circle circle(DeclFact field) {
        var name = field.kind() == DeclKind.FIELD
                ? field.annotations().stream()
                        .filter(a -> a.fqName().contains(".persistence."))
                        .flatMap(a -> a.attrStrings().getOrDefault("mappedBy", List.of()).stream())
                        .findFirst()
                        .orElse("")
                : "";
        var owner = field.ownerKey() == null ? null : program.declsByKey.get(field.ownerKey());
        var others = json.typesIn(field.fieldType());
        if (name.isEmpty() || owner == null || others.isEmpty()) {
            return null;
        }
        var other = others.get(others.size() - 1);
        for (var member : program.declsByOwner.getOrDefault(other.key(), List.of())) {
            if (member.decl().kind() == DeclKind.FIELD && member.decl().name().equals(name)) {
                return new Circle(owner.decl(), field, other, member.decl());
            }
        }
        return null;
    }

    private boolean isWritten(Circle circle) {
        return json.isWritten(circle.one(), circle.toOther())
                && json.isWritten(circle.other(), circle.back())
                && List.of(circle.one(), circle.toOther(), circle.other(), circle.back()).stream()
                        .noneMatch(EndlessRelationRule::stops);
    }

    private static boolean stops(DeclFact declaration) {
        return declaration.annotations().stream().anyMatch(a -> STOPS.contains(a.simpleName()));
    }

    /// Whether the `toString()` or `hashCode()` that Lombok writes has the field in it.
    private boolean isInText(DeclFact type, DeclFact field) {
        return type.annotations().stream().anyMatch(a -> a.fqName().equals("lombok.Data"))
                && type.annotations().stream()
                        .noneMatch(a -> Set.of("ToString", "EqualsAndHashCode").contains(a.simpleName()))
                && field.annotations().stream().noneMatch(EndlessRelationRule::isExclude)
                && program.declsByOwner.getOrDefault(type.key(), List.of()).stream()
                        .noneMatch(m -> !m.decl().isSynthetic()
                                && !m.decl().isGenerated()
                                && m.decl().body() != null
                                && Set.of("toString", "hashCode")
                                        .contains(m.decl().name())
                                && m.decl().pos().startOffset() != type.pos().startOffset());
    }

    private static boolean isExclude(AnnotationFact annotation) {
        return annotation.simpleName().equals("Exclude");
    }

    private Finding.Item finding(Circle circle, String message, String evidence, String fix) {
        var there = "`" + circle.one().name() + "." + circle.toOther().name() + "`";
        var back = "`" + circle.other().name() + "." + circle.back().name() + "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(circle.toOther().key())
                .message(there + " leads to " + back + " and back, which " + message)
                .pos(circle.toOther().pos())
                .evidence(List.of("the way back is here (" + circle.back().pos().location() + ")", evidence))
                .fix(fix)
                .legitIf("one of the two is always empty here — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

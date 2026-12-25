package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Components;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports handlers whose answer contains a password or another secret, because the class in it has one.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class SecretInResponseRule {
    private static final Pattern WORD = Pattern.compile("[A-Z]\\w*");
    /// Secrets that a client asks for: a login returns a token.
    private static final Pattern HANDED_OUT = Pattern.compile("(?i).*(?:token|jwt|key)");

    private static final Set<String> HIDES =
            Set.of("JsonIgnore", "JsonbTransient", "XmlTransient", "JsonBackReference", "Transient");

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;
    /// The classes of the program by their simple names, and null for a name that several have.
    private final Map<String, @Nullable DeclEntry> bySimpleName = new TreeMap<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new SecretInResponseRule(program, program.flow(), rule);
        for (var entry : program.prodDecls) {
            if (entry.decl().kind() == DeclKind.CLASS || entry.decl().kind() == DeclKind.RECORD) {
                check.bySimpleName.merge(entry.decl().name(), entry, (a, b) -> null);
            }
        }
        // Many handlers return the same class, which is one thing to fix.
        Map<String, Finding.Item> byField = new TreeMap<>();
        for (var entry : program.prodDecls) {
            var handler = entry.decl();
            if (handler.kind() == DeclKind.METHOD
                    && Components.isHandler(handler)
                    && handler.returnType() != null
                    && check.isData(handler)) {
                var words = WORD.matcher(handler.returnType().rawText());
                while (words.find()) {
                    var type = check.bySimpleName.get(words.group());
                    if (type != null) {
                        var secret = check.secretIn(type.decl());
                        if (secret != null && !check.isCleared(handler, secret)) {
                            byField.putIfAbsent(secret.key(), check.finding(handler, type.decl(), secret));
                        }
                    }
                }
            }
        }
        return List.copyOf(byField.values());
    }

    /// Whether the returned object becomes JSON, rather than the name of a page.
    private boolean isData(DeclFact handler) {
        var owner = handler.ownerKey() == null ? null : flow.components().declaration(handler.ownerKey());
        return owner != null
                && (has(handler, "ResponseBody")
                        || owner.annotations().stream()
                                .anyMatch(a -> Set.of("RestController", "ResponseBody", "Path")
                                                .contains(a.simpleName())
                                        || a.metaAnnotationFqNames().stream()
                                                .anyMatch(m -> m.endsWith(".ResponseBody"))));
    }

    private static boolean has(DeclFact declaration, String annotation) {
        return declaration.annotations().stream().anyMatch(a -> a.simpleName().equals(annotation));
    }

    /// The field of the class with a secret that nothing keeps out of the JSON, or null.
    private @Nullable DeclFact secretIn(DeclFact type) {
        for (var name : flow.program().supertypes(type.key())) {
            var owner = program.declsByKey.get(name);
            if (owner == null || isHiddenByClass(owner.decl())) {
                continue;
            }
            for (var member : program.declsByOwner.getOrDefault(name, List.of())) {
                var field = member.decl();
                if (field.kind() == DeclKind.FIELD
                        && !field.isStatic()
                        && SecretNames.isSecret(field.name())
                        && !HANDED_OUT.matcher(field.name()).matches()
                        && field.fieldType() != null
                        && field.fieldType().fqName().equals("java.lang.String")
                        && isWritten(owner.decl(), field)) {
                    return field;
                }
            }
        }
        return null;
    }

    private static boolean isHiddenByClass(DeclFact type) {
        return type.annotations().stream()
                .anyMatch(a -> a.simpleName().equals("JsonIgnoreProperties")
                        && a.stringArgs().stream().anyMatch(SecretNames::isSecret));
    }

    /// Whether the field has a getter, and neither of them says that it stays out.
    private boolean isWritten(DeclFact type, DeclFact field) {
        if (field.annotations().stream().anyMatch(SecretInResponseRule::hides)) {
            return false;
        }
        if (type.kind() == DeclKind.RECORD) {
            return true;
        }
        for (var member : program.declsByOwner.getOrDefault(type.key(), List.of())) {
            var getter = member.decl();
            if (getter.kind() == DeclKind.METHOD
                    && getter.params().isEmpty()
                    && getter.name().startsWith("get")
                    && CodeFlow.propertyOf(getter.name()).equals(CodeFlow.propertyOf(field.name()))) {
                return getter.annotations().stream().noneMatch(SecretInResponseRule::hides);
            }
        }
        return type.annotations().stream()
                .anyMatch(a -> Set.of("Data", "Getter", "Value").contains(a.simpleName()));
    }

    private static boolean hides(AnnotationFact annotation) {
        return HIDES.contains(annotation.simpleName())
                || annotation.settings().stream()
                        .anyMatch(s ->
                                s.contains("WRITE_ONLY") || s.replace(" ", "").equals("serialize=false"));
    }

    /// Whether the handler, or a method that it calls, takes the secret out first.
    private boolean isCleared(DeclFact handler, DeclFact secret) {
        var method = flow.program().method(handler.key());
        if (method == null) {
            return false;
        }
        var setter = "set" + Character.toUpperCase(secret.name().charAt(0))
                + secret.name().substring(1);
        var near = new ArrayList<>(List.of(method));
        for (var depth = 0; depth < 2; depth++) {
            for (var known : List.copyOf(near)) {
                known.code().forEach(i -> near.addAll(flow.functions().startedBy(known, i)));
            }
        }
        return near.stream()
                .flatMap(m -> m.code().stream())
                .anyMatch(i -> i.op() == Op.CALL && i.name().equals(setter));
    }

    private Finding.Item finding(DeclFact handler, DeclFact type, DeclFact secret) {
        var name = "`" + type.name() + "." + secret.name() + "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(secret.key())
                .message(name + " is sent to the client")
                .pos(secret.pos())
                .evidence(List.of(
                        "the handler `" + Program.simpleName(handler.ownerFqName() == null ? "" : handler.ownerFqName())
                                + "." + handler.name() + "` returns a `" + type.name() + "` ("
                                + handler.pos().location() + ")",
                        "every property with a getter ends up in the JSON"))
                .fix("return a class without the secret, or put `@JsonProperty(access = WRITE_ONLY)` on the field")
                .autofix(new Finding.Rewrite(
                        List.of(new Finding.Change(
                                secret.declPos(),
                                "\\A",
                                "@JsonProperty(access = JsonProperty.Access.WRITE_ONLY)\n"
                                        + " ".repeat(secret.declPos().column() - 1))),
                        List.of("com.fasterxml.jackson.annotation.JsonProperty")))
                .legitIf("the client has to get this secret — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

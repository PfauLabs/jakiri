package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.bugs.JsonTypes;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports handlers whose answer contains a password or another secret, because the class in it has one.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class SecretInResponseRule {
    /// Secrets that a client asks for: a login returns a token.
    private static final Pattern HANDED_OUT = Pattern.compile("(?i).*(?:token|jwt|key)");
    /// A class that is there to show a new secret once, such as `PasswordResetResult` or `ApiTokenCreated`.
    private static final Pattern SHOWS_SECRET = Pattern.compile(
            ".*(?:(?:Created|Generated|Initial|Issued|New|Rotated|Temporary|With)(?:Access|Api|App|Client|User)*"
                    + "(?:Password|Secret)"
                    + "|(?:Created|Generated|Issued|New|Rotated)(?:Access|Api|App|Client|User)*(?:Token|Key|Credentials?)"
                    + "|(?:Password|Secret|Token|Key|Credentials?)(?:Created|Creation|Generated|Issued|Reset|Rotat)).*");

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final JsonTypes json;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var json = new JsonTypes(program);
        var check = new SecretInResponseRule(program, program.flow(), rule, json);
        // Many handlers return the same class, which is one thing to fix.
        Map<String, Finding.Item> byField = new TreeMap<>();
        for (var response : json.responses()) {
            var isOnPurpose = SHOWS_SECRET.matcher(response.type().name()).matches();
            var secret = isOnPurpose ? null : check.secretIn(response.type());
            if (secret != null && !check.isCleared(response.handler(), secret)) {
                byField.putIfAbsent(secret.key(), check.finding(response.handler(), response.type(), secret));
            }
        }
        return List.copyOf(byField.values());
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
                if (field.isInstanceField()
                        && SecretNames.isSecret(field.name())
                        && !HANDED_OUT.matcher(field.name()).matches()
                        && field.fieldType() != null
                        && field.fieldType().fqName().equals("java.lang.String")
                        && json.isWritten(owner.decl(), field)) {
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
                .autofix(
                        secret.kind() == DeclKind.FIELD
                                ? Finding.Rewrite.annotate(
                                        secret.declPos(),
                                        "@JsonProperty(access = JsonProperty.Access.WRITE_ONLY)",
                                        "com.fasterxml.jackson.annotation.JsonProperty")
                                : null)
                .legitIf("the client has to get this secret — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

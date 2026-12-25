package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports servers that let the pages of any site make requests with the login of the user and read the answers.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class OpenCorsRule {
    private static final Set<String> PATTERNS =
            Set.of("allowedOriginPatterns", "addAllowedOriginPattern", "setAllowedOriginPatterns");
    private static final Set<String> CREDENTIALS = Set.of("allowCredentials", "setAllowCredentials");
    private static final Pattern DEVELOPMENT = Pattern.compile("(?i)(?:is)?(?:dev|debug|local|test).*");
    private static final Set<String> HEADERS = Set.of("setHeader", "addHeader", "header", "set", "add");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new OpenCorsRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        if (check.hasNoCookies(program)) {
            return findings;
        }
        for (var method : check.flow.reportableMethods()) {
            var open = check.openedBySpring(method);
            if (open == null) {
                open = check.openedByHeader(method);
            }
            if (open != null && !check.isForDevelopment(method)) {
                findings.add(check.finding(method.key(), check.flow.posOf(method, open)));
            }
        }
        for (var entry : program.prodDecls) {
            if (entry.decl().annotations().stream().anyMatch(OpenCorsRule::isOpen)) {
                findings.add(check.finding(entry.decl().key(), entry.decl().pos()));
            }
        }
        return findings;
    }

    /// Whether each request brings its token in a header, so that the browser has nothing to send by itself. It does
    /// send cookies and the password of `httpBasic`.
    private boolean hasNoCookies(Program program) {
        var isStateless = false;
        for (var method : flow.program().methods()) {
            for (var i : method.code()) {
                isStateless |= i.symbol().endsWith("SessionCreationPolicy#STATELESS");
                if (i.symbol().contains("Cookie")
                        || (i.isCall() && i.name().equals("httpBasic") && !isTurnedOff(method, i))) {
                    return false;
                }
            }
        }
        return isStateless
                && program.prodDecls.stream()
                        .flatMap(d -> d.decl().params().stream())
                        .flatMap(p -> p.annotationFqNames().stream())
                        .noneMatch(a -> a.contains("Cookie"));
    }

    /// `httpBasic().disable()`, `httpBasic(b -> b.disable())` and `httpBasic(AbstractHttpConfigurer::disable)`.
    private boolean isTurnedOff(Method method, Instruction call) {
        var functions = flow.functions();
        return Stream.concat(
                        functions.givenTo(method, call).stream().flatMap(m -> m.code().stream()),
                        Stream.concat(
                                method.code().stream().filter(i -> i.op() == Op.CALL && i.arg(0) == call.to()),
                                call.args().stream().skip(1).flatMap(a -> functions.origins(method, a).stream())))
                .anyMatch(i -> i.name().equals("disable"));
    }

    /// Whether the method asks for a mode of development, or only runs in such a profile.
    private boolean isForDevelopment(Method method) {
        return method.code().stream()
                        .anyMatch(i -> (i.isCall() || i.op() == Op.GET_FIELD)
                                && DEVELOPMENT.matcher(i.name()).matches())
                || Stream.of(method.key(), method.owner())
                        .anyMatch(d -> flow.components()
                                .has(
                                        d,
                                        a -> a.simpleName().equals("Profile")
                                                && a.stringArgs().stream()
                                                        .anyMatch(p -> DEVELOPMENT
                                                                .matcher(p)
                                                                .matches())));
    }

    private static boolean isOpen(AnnotationFact annotation) {
        return annotation.fqName().equals("org.springframework.web.bind.annotation.CrossOrigin")
                && annotation
                        .attrStrings()
                        .getOrDefault("allowCredentials", List.of())
                        .contains("true")
                && annotation
                        .attrStrings()
                        .getOrDefault("originPatterns", List.of())
                        .contains("*");
    }

    /// The call that allows every origin in a method that also allows cookies, or null.
    private @Nullable Instruction openedBySpring(Method method) {
        var allowsCookies = method.code().stream()
                .anyMatch(i -> isOfSpring(i) && CREDENTIALS.contains(i.name()) && isTrue(method, i.arg(1)));
        if (!allowsCookies) {
            return null;
        }
        return method.code().stream()
                .filter(i -> isOfSpring(i) && PATTERNS.contains(i.name()) && holds(method, i.arg(1), "*"))
                .findFirst()
                .orElse(null);
    }

    private static boolean isOfSpring(Instruction i) {
        return i.op() == Op.CALL
                && i.args().size() == 2
                && (i.symbol().contains(".cors.")
                        || i.symbol()
                                .startsWith("org.springframework.web.servlet.config.annotation.CorsRegistration#"));
    }

    private boolean isTrue(Method method, int register) {
        return flow.functions().origins(method, register).stream()
                .anyMatch(o -> (o.op() == Op.CONSTANT && o.symbol().equals("true"))
                        || (o.symbol().startsWith("java.lang.Boolean#valueOf(") && isTrue(method, o.arg(0))));
    }

    private boolean holds(Method method, int register, String text) {
        var strings = flow.strings(method, register);
        if (strings != null) {
            return strings.contains(text);
        }
        return flow.functions().origins(method, register).stream()
                .anyMatch(o -> o.isCall()
                        && o.args().stream().anyMatch(a -> List.of(text).equals(flow.strings(method, a))));
    }

    /// The call that sends the origin of the request back as the allowed one, or null.
    private @Nullable Instruction openedByHeader(Method method) {
        var allowsCookies = method.code().stream()
                .anyMatch(i ->
                        isHeader(method, i, "Access-Control-Allow-Credentials") && holds(method, i.arg(2), "true"));
        if (!allowsCookies) {
            return null;
        }
        return method.code().stream()
                .filter(i -> isHeader(method, i, "Access-Control-Allow-Origin")
                        && flow.taint().holds(method, i.arg(2))
                        && flow.functions().origins(method, i.arg(2)).stream()
                                .anyMatch(o -> o.name().equals("getHeader")))
                .findFirst()
                .orElse(null);
    }

    private boolean isHeader(Method method, Instruction i, String name) {
        return i.op() == Op.CALL && i.args().size() == 3 && HEADERS.contains(i.name()) && holds(method, i.arg(1), name);
    }

    private Finding.Item finding(String key, Pos pos) {
        return Finding.Item.builder()
                .rule(rule)
                .key(key)
                .message("any site can send requests with the cookies of your users and read the answers")
                .pos(pos)
                .evidence(List.of(
                        "every origin is allowed here, and `Access-Control-Allow-Credentials` is on",
                        "the browser then lets the page of a stranger act as the user who is logged in"))
                .fix("list the origins of your own pages")
                .legitIf("logins never use cookies, so there is nothing to send — suppress with `" + rule.suppression()
                        + "`")
                .build();
    }
}

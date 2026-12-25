package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Components;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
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

/// Reports a handler that changes something without a check of rights, where its neighbors all have one.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UnguardedEndpointRule {
    private static final int MIN_GUARDED = 3;

    private static final Set<String> GUARDS = Set.of(
            "PreAuthorize",
            "PostAuthorize",
            "Secured",
            "RolesAllowed",
            "SaCheckPermission",
            "SaCheckRole",
            "RequiresPermissions",
            "RequiresRoles",
            "RequiresAuthentication",
            "PermissionsAllowed");

    private static final Pattern OPEN =
            Pattern.compile(".*(?:PermitAll|DenyAll|Anonymous|Public|SaIgnore|NoAuth|Login).*");
    private static final Set<String> CHANGES =
            Set.of("PostMapping", "PutMapping", "DeleteMapping", "PatchMapping", "POST", "PUT", "DELETE", "PATCH");

    /// What a method uses that works out by itself who is asking.
    private static final Pattern WHO_ASKS = Pattern.compile(
            ".*(?:SecurityContext|SecurityUtils|Principal|Authentication|CurrentUser|getLoginId|getUserId|checkPermi|hasRole|StpUtil).*");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UnguardedEndpointRule(program.flow(), rule);
        Map<String, List<DeclFact>> handlers = new TreeMap<>();
        for (var entry : program.prodDecls) {
            var method = entry.decl();
            if (method.kind() == DeclKind.METHOD && method.ownerKey() != null && Components.isHandler(method)) {
                handlers.computeIfAbsent(method.ownerKey(), k -> new ArrayList<>())
                        .add(method);
            }
        }
        var findings = new ArrayList<Finding.Item>();
        handlers.forEach((owner, methods) -> {
            var type = check.flow.components().declaration(owner);
            var guarded =
                    methods.stream().filter(UnguardedEndpointRule::isGuarded).toList();
            if (type != null
                    && !isGuarded(type)
                    && guarded.size() >= MIN_GUARDED
                    && guarded.size() * 4 >= methods.size() * 3) {
                methods.stream()
                        .filter(m -> !isGuarded(m) && isChange(m) && check.asksDatabase(m) && !check.knowsWhoAsks(m))
                        .forEach(m -> findings.add(check.finding(m, guarded, methods.size())));
            }
        });
        return findings;
    }

    private static boolean isGuarded(DeclFact declaration) {
        return declaration.annotations().stream()
                .anyMatch(a -> GUARDS.contains(a.simpleName())
                        || a.metaAnnotationFqNames().stream()
                                .map(Program::simpleName)
                                .anyMatch(GUARDS::contains)
                        || OPEN.matcher(a.simpleName()).matches());
    }

    private static boolean isChange(DeclFact method) {
        return method.annotations().stream().map(AnnotationFact::simpleName).anyMatch(CHANGES::contains);
    }

    /// Whether the handler does more than hand out a file or a form.
    private boolean asksDatabase(DeclFact handler) {
        var method = flow.program().method(handler.key());
        return method != null && !flow.remote().way(method, Kind.DATABASE).isEmpty();
    }

    private boolean knowsWhoAsks(DeclFact handler) {
        if (handler.params().stream()
                .anyMatch(p -> WHO_ASKS.matcher(p.type().fqName()).matches()
                        || p.annotationFqNames().stream()
                                .anyMatch(a -> WHO_ASKS.matcher(a).matches()))) {
            return true;
        }
        var method = flow.program().method(handler.key());
        return method != null
                && method.code().stream()
                        .anyMatch(i -> i.isCall()
                                && (WHO_ASKS.matcher(i.symbol()).matches()
                                        || flow.functions().startedBy(method, i).stream()
                                                .flatMap(m -> m.code().stream())
                                                .anyMatch(c -> c.isCall()
                                                        && WHO_ASKS.matcher(c.symbol())
                                                                .matches())));
    }

    private Finding.Item finding(DeclFact method, List<DeclFact> guarded, int all) {
        var neighbor = guarded.get(0);
        var guard = neighbor.annotations().stream()
                .map(AnnotationFact::simpleName)
                .filter(GUARDS::contains)
                .findFirst()
                .orElse("a check");
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("`" + method.name() + "` checks no rights, as " + guarded.size() + " of the " + all
                        + " handlers in this class do")
                .pos(method.pos())
                .evidence(List.of(
                        "`" + neighbor.name() + "` has `@" + guard + "` ("
                                + neighbor.pos().location() + ")",
                        "neither the method nor what it calls asks who the user is"))
                .fix("add the annotation with the right that it takes")
                .legitIf("everyone may call it, or the configuration guards its path — suppress with `"
                        + rule.suppression() + "`")
                .build();
    }
}

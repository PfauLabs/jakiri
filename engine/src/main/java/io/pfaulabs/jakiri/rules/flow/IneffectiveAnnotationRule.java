package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import io.pfaulabs.jakiri.semantic.ProxyAnnotations;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Reports Spring annotations that never take effect: `@Transactional`, `@Async` or `@Cacheable` on a
/// method that production code only calls on `this`, past the proxy, and `@Scheduled`, `@Async`,
/// `@Cacheable`, `@Retryable` or `@PreAuthorize` in an application where nothing enables them.
@UtilityClass
public final class IneffectiveAnnotationRule {
    private static final int MAX_SHOWN = 4;
    private static final String TRANSACTIONAL = "org.springframework.transaction.annotation.Transactional";
    private static final String PROPAGATION = "org.springframework.transaction.annotation.Propagation#";
    private static final String SCHEDULED = "org.springframework.scheduling.annotation.Scheduled";
    private static final String ASYNC = "org.springframework.scheduling.annotation.Async";
    private static final String CACHEABLE = "org.springframework.cache.annotation.Cacheable";
    private static final String RETRYABLE = "org.springframework.retry.annotation.Retryable";
    private static final String METHOD_SECURITY =
            "org.springframework.security.config.annotation.method.configuration.Enable";
    private static final String SECURITY = "org.springframework.security.access.";
    private static final String BOOT_APPLICATION = "org.springframework.boot.autoconfigure.SpringBootApplication";

    private static final Map<String, String> ENABLERS = new TreeMap<>(Map.of(
            SCHEDULED, "org.springframework.scheduling.annotation.EnableScheduling",
            ASYNC, "org.springframework.scheduling.annotation.EnableAsync",
            CACHEABLE, "org.springframework.cache.annotation.EnableCaching",
            RETRYABLE, "org.springframework.retry.annotation.EnableRetry"));

    /// Libraries whose own configuration turns scheduling, async calls or caching on.
    private static final Set<String> SELF_ENABLING = Set.of(
            "jhipster-framework",
            "spring-boot-admin",
            "spring-cloud",
            "spring-integration",
            "spring-modulith",
            "spring-session");

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        if (usesAspectJ(program)) {
            return findings;
        }
        var solver = new Solver(program);
        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.METHOD || !program.isLive(d.key())) {
                continue;
            }
            for (var annotation : d.annotations()) {
                var enabler =
                        annotation.fqName().startsWith(SECURITY) ? METHOD_SECURITY : ENABLERS.get(annotation.fqName());
                if (enabler != null && solver.isNeverEnabled(entry, enabler)) {
                    findings.add(notEnabled(rule, d, annotation, enabler));
                } else if (ProxyAnnotations.SPRING.contains(annotation.fqName())) {
                    var calls = solver.selfCallsOnly(d);
                    if (!calls.isEmpty() && !solver.isRedundant(d, annotation, calls)) {
                        findings.add(bypassed(rule, d, annotation, calls));
                    }
                }
            }
        }
        return findings;
    }

    /// Load-time or compile-time weaving puts the behavior into the class itself, so a call on `this` works.
    private static boolean usesAspectJ(Program program) {
        return program.refsByTarget.containsKey("org.springframework.context.annotation.AdviceMode#ASPECTJ");
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Solver {
        private final Program program;
        private final Map<String, UnitFacts> units = new TreeMap<>();

        /// The production calls of the method if every one of them is on `this`, otherwise nothing.
        List<RefFact> selfCallsOnly(DeclFact method) {
            if (!method.overriddenKeys().isEmpty()
                    || !program.overridesBySuperKey
                            .getOrDefault(method.key(), Set.of())
                            .isEmpty()
                    || isCalledByFramework(method)
                    || program.facts.externalRefs().bytecodeMethods().contains(method.key())) {
                return List.of();
            }
            var calls = new ArrayList<RefFact>();
            var selfCalls = new TreeSet<String>();
            for (var ref : program.refsByTarget.getOrDefault(method.key(), List.of())) {
                if (!program.isProductionFile(ref.pos().file())) {
                    continue;
                }
                switch (ref.kind()) {
                    case SELF_CALL -> selfCalls.add(ref.pos().location());
                    case CALL -> calls.add(ref);
                    default -> {
                        return List.of(); // `this::load` handed to somebody else
                    }
                }
            }
            for (var call : calls) {
                if (!selfCalls.contains(call.pos().location())) {
                    return List.of();
                }
            }
            return List.copyOf(calls);
        }

        private boolean isCalledByFramework(DeclFact method) {
            for (var annotation : method.annotations()) {
                if (!ProxyAnnotations.SPRING.contains(annotation.fqName())
                        && (program.annotationMatchesAny(
                                        annotation, program.models.roots().bindingAnnotations())
                                || program.annotationMatchesAny(
                                        annotation, program.models.roots().entryAnnotations()))) {
                    return true;
                }
            }
            return false;
        }

        /// A transaction inside a transaction, or an async call inside an async one, adds nothing to lose.
        boolean isRedundant(DeclFact method, AnnotationFact annotation, List<RefFact> calls) {
            if (annotation.fqName().equals(TRANSACTIONAL)) {
                if (mentions(method, "NOT_SUPPORTED") || mentions(method, "NEVER") || mentions(method, "SUPPORTS")) {
                    return true;
                }
                if (mentions(method, "REQUIRES_NEW") || mentions(method, "NESTED")) {
                    return false;
                }
            }
            for (var call : calls) {
                if (!runsUnder(call.fromDeclKey(), annotation.fqName(), new TreeSet<>())) {
                    return false;
                }
            }
            return true;
        }

        private boolean mentions(DeclFact method, String propagation) {
            return program.refsFrom(method.key()).stream()
                    .anyMatch(r -> r.targetKey().equals(PROPAGATION + propagation));
        }

        /// The caller, its class or every caller of a private caller carries the annotation too.
        private boolean runsUnder(@Nullable String callerKey, String annotation, Set<String> seen) {
            var caller = callerKey == null ? null : program.declsByKey.get(callerKey);
            if (caller == null || !seen.add(caller.decl().key())) {
                return false;
            }
            var owner = caller.decl().ownerKey() == null
                    ? null
                    : program.declsByKey.get(caller.decl().ownerKey());
            if (program.hasMatchingAnnotation(caller.decl(), Set.of(annotation))
                    || (owner != null && program.hasMatchingAnnotation(owner.decl(), Set.of(annotation)))) {
                return true;
            }
            if (caller.decl().visibility() != Visibility.PRIVATE) {
                return false;
            }
            var callers = program.refsByTarget.getOrDefault(caller.decl().key(), List.of()).stream()
                    .filter(r -> r.kind() == RefKind.CALL)
                    .toList();
            return !callers.isEmpty() && callers.stream().allMatch(r -> runsUnder(r.fromDeclKey(), annotation, seen));
        }

        /// No application that contains the method has the enabler on any class it is built from.
        boolean isNeverEnabled(DeclEntry entry, String enabler) {
            if (units.isEmpty()) {
                program.facts.units().forEach(u -> units.put(u.unitId(), u));
            }
            var applications = 0;
            for (var unit : program.facts.units()) {
                if (unit.isTest() || !declares(unit, BOOT_APPLICATION)) {
                    continue;
                }
                var parts = closure(unit);
                if (!parts.contains(entry.unit().unitId())) {
                    continue;
                }
                applications++;
                for (var part : parts) {
                    var u = units.get(part);
                    if (u != null && (declares(u, enabler) || enablesByItself(u) || importsXml(u))) {
                        return false;
                    }
                }
            }
            return applications > 0;
        }

        private Set<String> closure(UnitFacts unit) {
            var found = new TreeSet<String>();
            var queue = new ArrayDeque<String>();
            found.add(unit.unitId());
            queue.add(unit.unitId());
            while (!queue.isEmpty()) {
                var u = units.get(queue.remove());
                if (u != null) {
                    u.dependencies().stream().filter(found::add).forEach(queue::add);
                }
            }
            return found;
        }

        private static boolean declares(UnitFacts unit, String annotation) {
            for (var d : unit.declarations()) {
                if (Program.isTypeDecl(d.kind())) {
                    for (var a : d.annotations()) {
                        if (isSame(a.fqName(), annotation)
                                || a.metaAnnotationFqNames().stream().anyMatch(n -> isSame(n, annotation))) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        /// There are several annotations for the security of methods, and each of them will do.
        private static boolean isSame(String annotation, String wanted) {
            return wanted.equals(METHOD_SECURITY) ? annotation.startsWith(wanted) : annotation.equals(wanted);
        }

        private static boolean enablesByItself(UnitFacts unit) {
            return SELF_ENABLING.stream()
                    .anyMatch(name -> unit.classpathJarNames().stream().anyMatch(jar -> jar.startsWith(name))
                            || unit.externalArtifacts().stream().anyMatch(a -> a.contains(":" + name)));
        }

        private static boolean importsXml(UnitFacts unit) {
            return declares(unit, "org.springframework.context.annotation.ImportResource");
        }
    }

    private static Finding.Item bypassed(
            Rules.Rule rule, DeclFact method, AnnotationFact annotation, List<RefFact> calls) {
        var name = "@" + annotation.simpleName();
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + annotation.simpleName())
                .message("`" + name + "` on `" + method.fqName()
                        + "` never takes effect: production code calls it only on" + " `this`")
                .pos(method.pos())
                .evidence(List.of(
                        calls.size() + " production call(s), all from inside the class: "
                                + Locations.of(calls, MAX_SHOWN),
                        "Spring applies `" + name + "` in a proxy around the bean, and a call on `this` does not pass"
                                + " through it"))
                .fix("move `" + method.name() + "` to another bean and call it there, or drop `" + name
                        + "` if it is not" + " needed")
                .legitIf(
                        "the class is woven by AspectJ, or something jakiri cannot see calls the method through the bean"
                                + " — suppress with `" + rule.suppression() + "`")
                .build();
    }

    private static Finding.Item notEnabled(
            Rules.Rule rule, DeclFact method, AnnotationFact annotation, String enabler) {
        var name = "@" + annotation.simpleName();
        var enablerName = enabler.equals(METHOD_SECURITY) ? "@EnableMethodSecurity" : "@" + Program.simpleName(enabler);
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + annotation.simpleName())
                .message("`" + name + "` on `" + method.fqName() + "` never takes effect: nothing declares `"
                        + enablerName + "`")
                .pos(method.pos())
                .evidence(List.of("no class of the applications that contain it, or of the modules they are built from,"
                        + " has `" + enablerName + "`"))
                .fix("add `" + enablerName + "` to a configuration class, or remove `" + name + "`")
                .legitIf("a library or an XML configuration enables it — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

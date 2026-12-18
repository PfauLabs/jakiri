package io.pfaulabs.jakiri.core;

import io.pfaulabs.deslop.jvm.model.MetaAnnotationMode;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Stateful resolver used by {@link LivenessAnalyzer} to expand reflective member references,
 * expression references (Resilience4j {@code fallbackMethod}, Spring {@code @Bean(initMethod)},
 * SpEL {@code @bean.method(...)}, {@code #root.target.*}, {@code T(pkg.Type).*}), and
 * runtime annotation queries.
 */
@RequiredArgsConstructor
final class AnnotationRefResolver {
    private static final Pattern EXPR_BEAN_MEMBER =
            Pattern.compile("(?<![A-Za-z0-9_$.])@([A-Za-z_$][A-Za-z0-9_$]*)\\.([A-Za-z_$][A-Za-z0-9_$]*)\\s*(\\()?");
    private static final Pattern EXPR_SELF_MEMBER =
            Pattern.compile("(?:#root\\.target|#this)\\.([A-Za-z_$][A-Za-z0-9_$]*)\\s*(\\()?");
    private static final Pattern EXPR_TYPE_MEMBER =
            Pattern.compile("\\bT\\(\\s*([A-Za-z_$][A-Za-z0-9_$.]*)\\s*\\)\\.([A-Za-z_$][A-Za-z0-9_$]*)\\s*(\\()?");

    private final Program program;
    private final LivenessAnalyzer liveness;
    private final Set<String> queriedMemberAnnos = new HashSet<>();
    private final Set<String> queriedTypeAnnos = new HashSet<>();
    private @Nullable Map<String, Set<String>> beanTargetsByName;
    private @Nullable Map<String, List<DeclEntry>> declsByAnnotation;

    boolean hasQueriedMemberAnnotation(DeclFact md) {
        return !queriedMemberAnnos.isEmpty() && program.hasMatchingAnnotation(md, queriedMemberAnnos);
    }

    void enqueueMemberRefs(DeclFact d) {
        var memberRefAttrs = program.models.roots().memberRefAttributes();
        if (memberRefAttrs.isEmpty()) {
            return;
        }
        for (var a : d.annotations()) {
            var attrs = matchingAttrNames(a, memberRefAttrs);
            if (attrs.isEmpty()) {
                continue;
            }
            var resolvedNames = extractMatchedAttrValues(a, attrs);
            if (resolvedNames.isEmpty()
                    && a.attrStrings().isEmpty()
                    && (a.simpleName().equals("MethodSource") || a.simpleName().equals("FieldSource"))) {
                enqueueMemberRefTarget(d, d.name());
                continue;
            }
            for (var raw : resolvedNames) {
                enqueueMemberRefTarget(d, raw);
            }
        }
    }

    void enqueueExprRefs(DeclFact d) {
        var exprRefAttrs = program.models.roots().exprRefAttributes();
        if (exprRefAttrs.isEmpty()) {
            return;
        }
        for (var a : d.annotations()) {
            var attrs = matchingAttrNames(a, exprRefAttrs);
            if (attrs.isEmpty()) {
                continue;
            }
            for (var expr : extractMatchedAttrValues(a, attrs)) {
                enqueueExprRefTargets(d, expr);
            }
        }
    }

    void activateReflectiveQuery(RefFact r) {
        var isTypeQuery = r.kind() == RefKind.REFLECTIVE_TYPE_ANNOTATION_QUERY;
        if (!isTypeQuery && r.kind() != RefKind.REFLECTIVE_ANNOTATION_QUERY) {
            return;
        }
        var targetKey = r.targetKey();
        var targetEntry = targetKey != null ? program.declsByKey.get(targetKey) : null;
        if (targetEntry == null
                || targetEntry.decl().kind() != DeclKind.ANNOTATION
                || !(isTypeQuery ? queriedTypeAnnos : queriedMemberAnnos).add(targetKey)) {
            return;
        }
        if (declsByAnnotation == null) {
            declsByAnnotation = buildDeclsByAnnotation();
        }
        for (var entry : declsByAnnotation.getOrDefault(targetKey, List.of())) {
            var d = entry.decl();
            if (isTypeQuery) {
                if (!Program.isTypeDecl(d.kind())) continue;
                liveness.markRootAndEnqueue(d.key());
                for (var m : program.declsByOwner.getOrDefault(d.key(), List.of())) {
                    if (m.decl().kind() == DeclKind.CONSTRUCTOR) {
                        liveness.markRootAndEnqueue(m.decl().key());
                    }
                }
            } else if (!Program.isTypeDecl(d.kind()) && d.ownerKey() != null && liveness.isLive(d.ownerKey())) {
                liveness.markRootAndEnqueue(d.key());
            }
        }
    }

    private Map<String, Set<String>> beanTargetsByName() {
        if (beanTargetsByName != null) {
            return beanTargetsByName;
        }
        var byName = new HashMap<String, Set<String>>();
        for (var entry : program.declsByKey.values()) {
            var d = entry.decl();
            if (d.annotations().isEmpty()) {
                continue;
            }
            if (Program.isTypeDecl(d.kind())) {
                registerMatchingBeanNames(d, d.key(), decapitalizeBeanName(d.name()), true, byName);
            } else if (d.kind() == DeclKind.METHOD
                    && d.returnType() != null
                    && !d.returnType().isPrimitive()
                    && !"void".equals(d.returnType().fqName())) {
                registerMatchingBeanNames(d, d.returnType().fqName(), d.name(), false, byName);
            }
        }
        beanTargetsByName = byName;
        return byName;
    }

    private void registerMatchingBeanNames(
            DeclFact d,
            String targetKey,
            String defaultName,
            boolean includeInstantiated,
            Map<String, Set<String>> byName) {
        var roots = program.models.roots();
        var entries = roots.entryAnnotations();
        var instantiated = roots.instantiatedAnnotations();
        var matched = false;
        var hasExplicitName = false;
        for (var a : d.annotations()) {
            if ((includeInstantiated && program.annotationMatchesAny(a, instantiated))
                    || program.annotationMatchesAny(a, entries)) {
                matched = true;
                hasExplicitName |= registerExplicitBeanNames(a, targetKey, byName);
            }
        }
        if (matched && !hasExplicitName) {
            registerBeanName(defaultName, targetKey, byName);
        }
    }

    private Set<String> matchingAttrNames(AnnotationFact a, Map<String, Set<String>> attrSpecs) {
        var direct = attrSpecs.get(a.fqName());
        if (direct != null) {
            return direct;
        }
        var bySimple = attrSpecs.get(a.simpleName());
        if (bySimple != null) {
            return bySimple;
        }
        if (program.models.metaAnnotationMode() == MetaAnnotationMode.OFF) {
            return Set.of();
        }
        var metas = program.models.metaAnnotationMode() == MetaAnnotationMode.ALL
                ? a.metaAnnotationFqNames()
                : program.projectMetaClosure(a.fqName());
        for (var meta : metas) {
            var matched = attrSpecs.get(meta);
            if (matched != null) {
                return matched;
            }
        }
        return Set.of();
    }

    private static List<String> extractMatchedAttrValues(AnnotationFact a, Set<String> attrs) {
        if (attrs.contains("*")) {
            return a.stringArgs();
        }
        var vals = new ArrayList<String>();
        for (var attr : attrs) {
            var found = a.attrStrings().get(attr);
            if (found != null) {
                vals.addAll(found);
            }
        }
        return vals;
    }

    private void enqueueMemberRefTarget(DeclFact source, String rawRef) {
        if (rawRef == null || rawRef.isBlank()) {
            return;
        }
        var cleaned = rawRef.trim();
        var paren = cleaned.indexOf('(');
        if (paren > 0) {
            cleaned = cleaned.substring(0, paren).trim();
        }
        var hash = cleaned.indexOf('#');
        if (hash > 0 && hash < cleaned.length() - 1) {
            var targetOwner = cleaned.substring(0, hash).replace('$', '.').trim();
            var memberName = cleaned.substring(hash + 1).trim();
            liveness.enqueueMatchingMembers(targetOwner, memberName);
            return;
        }
        enqueueOnEnclosingOwners(source, cleaned, true);
        if (source.returnType() != null && source.returnType().fqName() != null) {
            liveness.enqueueMatchingMembers(source.returnType().fqName(), cleaned);
        }
    }

    private void enqueueExprRefTargets(DeclFact source, String expr) {
        if (expr == null || expr.isBlank()) {
            return;
        }
        if (expr.indexOf('@') >= 0) {
            var m = EXPR_BEAN_MEMBER.matcher(expr);
            while (m.find()) {
                var beanName = m.group(1);
                var memberName = m.group(2);
                var isCall = m.group(3) != null;
                for (var ownerKey : beanTargetsByName().getOrDefault(beanName, Set.of())) {
                    enqueueExprMember(ownerKey, memberName, isCall);
                }
            }
        }
        if (expr.indexOf('#') >= 0) {
            var m = EXPR_SELF_MEMBER.matcher(expr);
            while (m.find()) {
                enqueueOnEnclosingOwners(source, m.group(1), m.group(2) != null);
            }
        }
        if (expr.contains("T(")) {
            var m = EXPR_TYPE_MEMBER.matcher(expr);
            while (m.find()) {
                var targetOwner = m.group(1).replace('$', '.');
                enqueueExprMember(targetOwner, m.group(2), m.group(3) != null);
            }
        }
    }

    private void enqueueOnEnclosingOwners(DeclFact source, String memberName, boolean isCall) {
        var ownerKey = Program.isTypeDecl(source.kind()) ? source.key() : source.ownerKey();
        var seenOwners = new HashSet<String>();
        while (ownerKey != null && seenOwners.add(ownerKey)) {
            enqueueExprMember(ownerKey, memberName, isCall);
            var ownerEntry = program.declsByKey.get(ownerKey);
            ownerKey = ownerEntry != null ? ownerEntry.decl().ownerKey() : null;
        }
    }

    private void enqueueExprMember(String ownerKey, String memberName, boolean isCall) {
        liveness.enqueueMatchingMembers(ownerKey, memberName);
        if (!isCall && !memberName.isEmpty()) {
            var cap = Character.toUpperCase(memberName.charAt(0)) + memberName.substring(1);
            liveness.enqueueMatchingMembers(ownerKey, "get" + cap);
            liveness.enqueueMatchingMembers(ownerKey, "is" + cap);
        }
    }

    private static boolean registerExplicitBeanNames(
            AnnotationFact a, String targetKey, Map<String, Set<String>> byName) {
        var added = false;
        for (var attr : List.of("value", "name")) {
            var vals = a.attrStrings().get(attr);
            if (vals == null) {
                continue;
            }
            for (var raw : vals) {
                if (isSimpleIdentifier(raw)) {
                    registerBeanName(raw, targetKey, byName);
                    added = true;
                }
            }
        }
        return added;
    }

    private static void registerBeanName(String beanName, String targetKey, Map<String, Set<String>> byName) {
        if (beanName != null && !beanName.isEmpty() && targetKey != null && !targetKey.isEmpty()) {
            byName.computeIfAbsent(beanName, k -> new TreeSet<>()).add(targetKey);
        }
    }

    private static boolean isSimpleIdentifier(String s) {
        if (s == null || s.isEmpty() || !Character.isJavaIdentifierStart(s.charAt(0))) {
            return false;
        }
        for (var i = 1; i < s.length(); i++) {
            if (!Character.isJavaIdentifierPart(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private Map<String, List<DeclEntry>> buildDeclsByAnnotation() {
        var byAnn = new HashMap<String, List<DeclEntry>>();
        var mode = program.models.metaAnnotationMode();
        for (var entry : program.declsByKey.values()) {
            var annos = entry.decl().annotations();
            if (annos.isEmpty()) continue;
            var seen = new HashSet<String>();
            for (var a : annos) {
                if (a.fqName() != null && !a.fqName().isEmpty() && seen.add(a.fqName())) {
                    byAnn.computeIfAbsent(a.fqName(), k -> new ArrayList<>()).add(entry);
                }
                var metas = switch (mode) {
                    case OFF -> List.<String>of();
                    case ALL -> a.metaAnnotationFqNames();
                    case PROJECT -> program.projectMetaClosure(a.fqName());
                };
                for (var meta : metas) {
                    if (!meta.isEmpty() && seen.add(meta)) {
                        byAnn.computeIfAbsent(meta, k -> new ArrayList<>()).add(entry);
                    }
                }
            }
        }
        return byAnn;
    }

    private static String decapitalizeBeanName(String name) {
        if (name == null || name.isEmpty()) {
            return "";
        }
        if (name.length() > 1 && Character.isUpperCase(name.charAt(0)) && Character.isUpperCase(name.charAt(1))) {
            return name;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}

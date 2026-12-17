package io.pfaulabs.jakiri.core;

import io.pfaulabs.deslop.jvm.model.MetaAnnotationMode;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/**
 * Resolves reflective member references and expression references (e.g. Resilience4j
 * {@code fallbackMethod}, Spring {@code @Bean(initMethod)}, SpEL {@code @bean.method(...)},
 * {@code #root.target.*}, {@code T(pkg.Type).*}) declared in annotation string attributes.
 */
@UtilityClass
final class AnnotationRefResolver {
    private static final Pattern EXPR_BEAN_MEMBER = Pattern.compile(
            "(?<![A-Za-z0-9_$.])@([A-Za-z_$][A-Za-z0-9_$]*)\\.([A-Za-z_$][A-Za-z0-9_$]*)\\s*(\\()?"
    );
    private static final Pattern EXPR_SELF_MEMBER = Pattern.compile(
            "(?:#root\\.target|#this)\\.([A-Za-z_$][A-Za-z0-9_$]*)\\s*(\\()?"
    );
    private static final Pattern EXPR_TYPE_MEMBER = Pattern.compile(
            "\\bT\\(\\s*([A-Za-z_$][A-Za-z0-9_$.]*)\\s*\\)\\.([A-Za-z_$][A-Za-z0-9_$]*)\\s*(\\()?"
    );

    static void enqueueMemberRefs(Program program, DeclFact d, Deque<String> queue) {
        var memberRefAttrs = program.models.roots().memberRefAttributes();
        if (memberRefAttrs.isEmpty()) {
            return;
        }
        for (var a : d.annotations()) {
            var attrs = matchingAttrNames(program, a, memberRefAttrs);
            if (attrs.isEmpty()) {
                continue;
            }
            var resolvedNames = extractMatchedAttrValues(a, attrs);
            if (resolvedNames.isEmpty() && a.attrStrings().isEmpty()
                    && (a.simpleName().equals("MethodSource") || a.simpleName().equals("FieldSource"))) {
                enqueueMemberRefTarget(program, d, d.name(), queue);
                continue;
            }
            for (var raw : resolvedNames) {
                enqueueMemberRefTarget(program, d, raw, queue);
            }
        }
    }

    static Map<String, Set<String>> enqueueExprRefs(
            Program program,
            DeclFact d,
            Map<String, Set<String>> beanTargetsByName,
            Deque<String> queue
    ) {
        var exprRefAttrs = program.models.roots().exprRefAttributes();
        if (exprRefAttrs.isEmpty()) {
            return beanTargetsByName;
        }
        for (var a : d.annotations()) {
            var attrs = matchingAttrNames(program, a, exprRefAttrs);
            if (attrs.isEmpty()) {
                continue;
            }
            for (var expr : extractMatchedAttrValues(a, attrs)) {
                beanTargetsByName = enqueueExprRefTargets(program, d, expr, beanTargetsByName, queue);
            }
        }
        return beanTargetsByName;
    }

    private static Map<String, Set<String>> buildBeanTargetsByName(Program program) {
        var byName = new HashMap<String, Set<String>>();
        for (var entry : program.declsByKey.values()) {
            var d = entry.decl();
            if (d.annotations().isEmpty()) {
                continue;
            }
            if (Program.isTypeDecl(d.kind())) {
                registerMatchingBeanNames(program, d, d.key(), decapitalizeBeanName(d.name()), true, byName);
            } else if (d.kind() == DeclKind.METHOD
                    && d.returnType() != null
                    && !d.returnType().isPrimitive()
                    && !"void".equals(d.returnType().fqName())) {
                registerMatchingBeanNames(program, d, d.returnType().fqName(), d.name(), false, byName);
            }
        }
        return byName;
    }

    private static void registerMatchingBeanNames(
            Program program,
            DeclFact d,
            String targetKey,
            String defaultName,
            boolean includeInstantiated,
            Map<String, Set<String>> byName
    ) {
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

    private static Set<String> matchingAttrNames(
            Program program, AnnotationFact a, Map<String, Set<String>> attrSpecs
    ) {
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

    private static void enqueueMemberRefTarget(Program program, DeclFact source, String rawRef, Deque<String> queue) {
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
            program.enqueueMatchingMembers(targetOwner, memberName, queue);
            return;
        }
        // Check declaring/enclosing type (and outer types for @Nested) plus returned bean type (e.g. @Bean(initMethod = ...))
        enqueueOnEnclosingOwners(program, source, cleaned, true, queue);
        if (source.returnType() != null && source.returnType().fqName() != null) {
            program.enqueueMatchingMembers(source.returnType().fqName(), cleaned, queue);
        }
    }

    private static Map<String, Set<String>> enqueueExprRefTargets(
            Program program,
            DeclFact source,
            String expr,
            Map<String, Set<String>> beanTargetsByName,
            Deque<String> queue
    ) {
        if (expr == null || expr.isBlank()) {
            return beanTargetsByName;
        }
        if (expr.indexOf('@') >= 0) {
            var m = EXPR_BEAN_MEMBER.matcher(expr);
            while (m.find()) {
                if (beanTargetsByName == null) {
                    beanTargetsByName = buildBeanTargetsByName(program);
                }
                var beanName = m.group(1);
                var memberName = m.group(2);
                var isCall = m.group(3) != null;
                for (var ownerKey : beanTargetsByName.getOrDefault(beanName, Set.of())) {
                    enqueueExprMember(program, ownerKey, memberName, isCall, queue);
                }
            }
        }
        if (expr.indexOf('#') >= 0) {
            var m = EXPR_SELF_MEMBER.matcher(expr);
            while (m.find()) {
                enqueueOnEnclosingOwners(program, source, m.group(1), m.group(2) != null, queue);
            }
        }
        if (expr.contains("T(")) {
            var m = EXPR_TYPE_MEMBER.matcher(expr);
            while (m.find()) {
                var targetOwner = m.group(1).replace('$', '.');
                enqueueExprMember(program, targetOwner, m.group(2), m.group(3) != null, queue);
            }
        }
        return beanTargetsByName;
    }

    private static void enqueueOnEnclosingOwners(
            Program program, DeclFact source, String memberName, boolean isCall, Deque<String> queue
    ) {
        var ownerKey = Program.isTypeDecl(source.kind()) ? source.key() : source.ownerKey();
        var seenOwners = new HashSet<String>();
        while (ownerKey != null && seenOwners.add(ownerKey)) {
            enqueueExprMember(program, ownerKey, memberName, isCall, queue);
            var ownerEntry = program.declsByKey.get(ownerKey);
            ownerKey = ownerEntry != null ? ownerEntry.decl().ownerKey() : null;
        }
    }

    private static void enqueueExprMember(
            Program program, String ownerKey, String memberName, boolean isCall, Deque<String> queue
    ) {
        program.enqueueMatchingMembers(ownerKey, memberName, queue);
        if (!isCall && !memberName.isEmpty()) {
            var cap = Character.toUpperCase(memberName.charAt(0)) + memberName.substring(1);
            program.enqueueMatchingMembers(ownerKey, "get" + cap, queue);
            program.enqueueMatchingMembers(ownerKey, "is" + cap, queue);
        }
    }

    private static boolean registerExplicitBeanNames(
            AnnotationFact a, String targetKey, Map<String, Set<String>> byName
    ) {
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

    static Map<String, List<DeclEntry>> activateReflectiveQuery(
            Program program,
            RefFact r,
            Set<String> queriedMemberAnnos,
            Set<String> queriedTypeAnnos,
            Map<String, List<DeclEntry>> declsByAnnotation,
            Deque<String> queue
    ) {
        var isTypeQuery = r.kind() == RefKind.REFLECTIVE_TYPE_ANNOTATION_QUERY;
        if (!isTypeQuery && r.kind() != RefKind.REFLECTIVE_ANNOTATION_QUERY) {
            return declsByAnnotation;
        }
        var targetKey = r.targetKey();
        var targetEntry = targetKey != null ? program.declsByKey.get(targetKey) : null;
        if (targetEntry == null || targetEntry.decl().kind() != DeclKind.ANNOTATION
                || !(isTypeQuery ? queriedTypeAnnos : queriedMemberAnnos).add(targetKey)) {
            return declsByAnnotation;
        }
        if (declsByAnnotation == null) {
            declsByAnnotation = buildDeclsByAnnotation(program);
        }
        for (var entry : declsByAnnotation.getOrDefault(targetKey, List.of())) {
            var d = entry.decl();
            if (isTypeQuery) {
                if (!Program.isTypeDecl(d.kind())) continue;
                program.rootKeys.add(d.key());
                program.enqueueIfPresent(d.key(), queue);
                for (var m : program.declsByOwner.getOrDefault(d.key(), List.of())) {
                    if (m.decl().kind() == DeclKind.CONSTRUCTOR) {
                        program.rootKeys.add(m.decl().key());
                        program.enqueueIfPresent(m.decl().key(), queue);
                    }
                }
            } else if (!Program.isTypeDecl(d.kind()) && d.ownerKey() != null && program.isLive(d.ownerKey())) {
                program.rootKeys.add(d.key());
                program.enqueueIfPresent(d.key(), queue);
            }
        }
        return declsByAnnotation;
    }

    private static Map<String, List<DeclEntry>> buildDeclsByAnnotation(Program program) {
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

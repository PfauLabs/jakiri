package io.pfaulabs.jakiri.core;

import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet; // determinism: lookup only
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Closed-world whole-program reachability BFS from entry roots, tracking framework bindings,
 * GraphQL schema fields, reflective interface projections, and annotation/SpEL references.
 */
final class LivenessAnalyzer {

    record Result(Set<String> rootKeys, Set<String> liveKeys) {}

    private final Program program;
    private final Map<String, List<RefFact>> refsBySourceDecl;
    private final Set<String> rootKeys = new LinkedHashSet<>();
    private final Set<String> liveKeys = new HashSet<>();
    private final Deque<String> queue = new ArrayDeque<>();
    private final Set<String> allGraphqlFields;
    private final AnnotationRefResolver annotationRefs;

    private LivenessAnalyzer(Program program, Set<String> initialRoots, Map<String, List<RefFact>> refsBySourceDecl) {
        this.program = program;
        this.refsBySourceDecl = refsBySourceDecl;
        this.allGraphqlFields = collectAllGraphqlFields(program);
        this.annotationRefs = new AnnotationRefResolver(program, this);
        this.rootKeys.addAll(initialRoots);
        this.liveKeys.addAll(initialRoots);
        this.queue.addAll(initialRoots);
    }

    static Result compute(Program program, Set<String> initialRoots, Map<String, List<RefFact>> refsBySourceDecl) {
        return new LivenessAnalyzer(program, initialRoots, refsBySourceDecl).run();
    }

    private Result run() {
        while (!queue.isEmpty()) {
            var cur = queue.poll();
            var entry = program.declsByKey.get(cur);
            if (entry == null) {
                continue;
            }
            var d = entry.decl();

            // If a member is live, its enclosing owner type is live
            enqueueIfPresent(d.ownerKey());
            if (Program.isTypeDecl(d.kind())) {
                enqueueLiveTypeMembers(cur, entry);
            }

            // Bidirectional override propagation
            for (var ovKey : program.overridesBySuperKey.getOrDefault(cur, Set.of())) {
                enqueueIfPresent(ovKey);
            }
            for (var supKey : d.overriddenKeys()) {
                enqueueIfPresent(supKey);
            }

            // Follow all outgoing references from this declaration
            for (var r : refsBySourceDecl.getOrDefault(cur, List.of())) {
                enqueueIfPresent(r.targetKey());
                enqueueIfPresent(r.targetOwnerFqName());
                annotationRefs.activateReflectiveQuery(r);
            }

            // Follow reflective member & expression references declared in annotation attributes
            if (!d.annotations().isEmpty()) {
                annotationRefs.enqueueMemberRefs(d);
                annotationRefs.enqueueExprRefs(d);
            }
        }
        return new Result(Collections.unmodifiableSet(rootKeys), liveKeys);
    }

    boolean isLive(String key) {
        return liveKeys.contains(key);
    }

    void markRootAndEnqueue(String key) {
        rootKeys.add(key);
        enqueueIfPresent(key);
    }

    void enqueueMatchingMembers(String ownerKey, String memberName) {
        if (memberName.isEmpty()) {
            return;
        }
        for (var cur : program.supertypeClosure(ownerKey)) {
            for (var member : program.declsByOwner.getOrDefault(cur, List.of())) {
                var md = member.decl();
                if ((md.kind() == DeclKind.METHOD || md.kind() == DeclKind.FIELD)
                        && md.name().equals(memberName)
                        && program.declsByKey.containsKey(md.key())) {
                    markRootAndEnqueue(md.key());
                }
            }
        }
    }

    private void enqueueIfPresent(@Nullable String key) {
        if (key != null && program.declsByKey.containsKey(key) && liveKeys.add(key)) {
            queue.add(key);
        }
    }

    private void enqueueLiveTypeMembers(String typeKey, DeclEntry entry) {
        var d = entry.decl();
        for (var sup : d.supertypes()) {
            enqueueIfPresent(sup);
        }
        var members = program.declsByOwner.getOrDefault(typeKey, List.of());
        var hasFrameworkAnnotatedField = false;
        var hasNativeMethod = program.hasNativeMethod(typeKey);
        for (var member : members) {
            var md = member.decl();
            if (md.kind() == DeclKind.FIELD && program.hasFrameworkBindingAnnotation(md)) {
                hasFrameworkAnnotatedField = true;
                break;
            }
        }
        var isConfigHolder = program.isConfigClass(d) || program.isNestedInConfigClass(d);
        var hasSerializerTypeAnnotation = hasSerializerTypeAnnotation(d);
        var localReflective = program.hasReflectiveSerializer(entry.unit());
        var referencedByReflectiveUnit = localReflective || isInOrReferencedByReflectiveUnit(typeKey, entry);
        var isReflectiveProjection = isReflectiveInterfaceProjection(typeKey, entry);
        var directGraphqlFields =
                program.facts.externalRefs().graphqlTypeFields().getOrDefault(d.name(), Set.of());
        for (var member : members) {
            var md = member.decl();
            var reflectivelyActivated = !Program.isTypeDecl(md.kind()) && annotationRefs.hasQueriedMemberAnnotation(md);
            if (reflectivelyActivated) {
                rootKeys.add(md.key());
            }
            if ((reflectivelyActivated
                            || shouldKeepTypeMemberLive(
                                    d,
                                    md,
                                    isConfigHolder,
                                    hasFrameworkAnnotatedField,
                                    hasSerializerTypeAnnotation,
                                    localReflective,
                                    referencedByReflectiveUnit,
                                    hasNativeMethod,
                                    isReflectiveProjection)
                            || program.hasFrameworkBindingAnnotation(md)
                            || (!allGraphqlFields.isEmpty()
                                    && matchesGraphqlField(md, allGraphqlFields, directGraphqlFields)))
                    && liveKeys.add(md.key())) {
                queue.add(md.key());
            }
        }
    }

    private boolean hasSerializerTypeAnnotation(DeclFact owner) {
        var serializerAnnos = program.models.reflection().serializerTypeAnnotations();
        if (serializerAnnos.isEmpty()) {
            return false;
        }
        if (program.hasMatchingAnnotation(owner, serializerAnnos)) {
            return true;
        }
        for (var sup : program.supertypeClosure(owner.fqName())) {
            if (!sup.equals(owner.fqName())) {
                var supEntry = program.declsByKey.get(sup);
                if (supEntry != null && program.hasMatchingAnnotation(supEntry.decl(), serializerAnnos)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<String> collectAllGraphqlFields(Program program) {
        var schema = program.facts.externalRefs().graphqlTypeFields();
        if (schema.isEmpty()) {
            return Set.of();
        }
        var all = new HashSet<String>();
        for (var fields : schema.values()) {
            all.addAll(fields);
        }
        return Set.copyOf(all);
    }

    private static boolean matchesGraphqlField(
            DeclFact member, Set<String> allGraphqlFields, Set<String> directGraphqlFields) {
        if (member.isStatic()) {
            return false;
        }
        var name = member.name();
        if (member.kind() == DeclKind.FIELD) {
            return directGraphqlFields.contains(name)
                    || (member.visibility() == Visibility.PUBLIC && allGraphqlFields.contains(name));
        }
        if (member.kind() != DeclKind.METHOD || member.visibility() != Visibility.PUBLIC) {
            return false;
        }
        // graphql-java's PropertyDataFetcher resolves fields by property name on whatever Java type
        // the parent resolver returned, even when the GraphQL type name differs from the Java class name.
        if (member.params().isEmpty()
                && member.returnType() != null
                && !member.returnType().fqName().equals("void")) {
            return allGraphqlFields.contains(name)
                    || matchesPrefixedProperty(name, "get", allGraphqlFields)
                    || matchesPrefixedProperty(name, "is", allGraphqlFields);
        }
        return member.params().size() == 1 && matchesPrefixedProperty(name, "set", allGraphqlFields);
    }

    private static boolean matchesPrefixedProperty(String methodName, String prefix, Set<String> fieldNames) {
        var pLen = prefix.length();
        if (methodName.length() <= pLen || !methodName.startsWith(prefix)) {
            return false;
        }
        var first = methodName.charAt(pLen);
        if (!Character.isUpperCase(first)) {
            return false;
        }
        var prop = Character.toLowerCase(first) + methodName.substring(pLen + 1);
        return fieldNames.contains(prop) || fieldNames.contains(methodName.substring(pLen));
    }

    private boolean isReflectiveInterfaceProjection(String typeKey, DeclEntry entry) {
        if (entry.decl().kind() != DeclKind.INTERFACE) {
            return false;
        }
        var visited = new HashSet<String>();
        var stack = new ArrayDeque<String>();
        visited.add(typeKey);
        stack.push(typeKey);
        var anyReflective = false;
        while (!stack.isEmpty()) {
            var cur = stack.pop();
            var curEntry = program.declsByKey.get(cur);
            if (!anyReflective && curEntry != null && isInOrReferencedByReflectiveUnit(cur, curEntry)) {
                anyReflective = true;
            }
            for (var subFq : program.implementorsBySuperFq.getOrDefault(cur, Set.of())) {
                var sub = program.declsByKey.get(subFq);
                if (sub == null || sub.decl().kind() != DeclKind.INTERFACE) {
                    return false;
                }
                if (visited.add(subFq)) {
                    stack.push(subFq);
                }
            }
        }
        return anyReflective;
    }

    private boolean isInOrReferencedByReflectiveUnit(String typeKey, DeclEntry entry) {
        if (program.hasReflectiveSerializer(entry.unit())) {
            return true;
        }
        for (var r : program.refsByTarget.getOrDefault(typeKey, List.of())) {
            if (r.fromDeclKey() != null) {
                var caller = program.declsByKey.get(r.fromDeclKey());
                if (caller != null && program.hasReflectiveSerializer(caller.unit())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean shouldKeepTypeMemberLive(
            DeclFact owner,
            DeclFact member,
            boolean isConfigHolder,
            boolean hasFrameworkAnnotatedField,
            boolean hasSerializerTypeAnnotation,
            boolean localReflective,
            boolean referencedByReflectiveUnit,
            boolean hasNativeMethod,
            boolean isReflectiveProjection) {
        return member.isOverride()
                || member.kind() == DeclKind.RECORD_COMPONENT
                || member.kind() == DeclKind.ENUM_CONSTANT
                || (owner.kind() == DeclKind.ANNOTATION && member.kind() == DeclKind.METHOD)
                || (isConfigHolder
                        && ((member.visibility() == Visibility.PUBLIC
                                        && member.kind() == DeclKind.METHOD
                                        && member.name().startsWith("set")
                                        && member.params().size() == 1)
                                || (member.kind() == DeclKind.CONSTRUCTOR
                                        && (member.visibility() == Visibility.PUBLIC
                                                || member.visibility() == Visibility.PACKAGE))))
                || (hasFrameworkAnnotatedField
                        && member.kind() == DeclKind.CONSTRUCTOR
                        && member.params().isEmpty())
                || Program.isStandardObjectOrSerializationMethod(member)
                || (hasSerializerTypeAnnotation && isSerializerTypeMember(member))
                || (localReflective
                        && ((member.kind() == DeclKind.FIELD && !member.isStatic())
                                || member.kind() == DeclKind.CONSTRUCTOR))
                || (referencedByReflectiveUnit
                        && member.kind() == DeclKind.CONSTRUCTOR
                        && member.params().isEmpty())
                || (isReflectiveProjection && isProjectionAccessorMethod(member))
                || (hasNativeMethod && member.kind() == DeclKind.FIELD);
    }

    private static boolean isSerializerTypeMember(DeclFact member) {
        if (member.kind() == DeclKind.CONSTRUCTOR) {
            return true;
        }
        if (member.isStatic()) {
            return false;
        }
        if (member.kind() == DeclKind.FIELD) {
            return true;
        }
        if (member.kind() != DeclKind.METHOD || member.visibility() != Visibility.PUBLIC) {
            return false;
        }
        if (member.params().isEmpty()
                && member.returnType() != null
                && !member.returnType().fqName().equals("void")) {
            return hasBeanPrefix(member.name(), "get") || hasBeanPrefix(member.name(), "is");
        }
        return member.params().size() == 1 && hasBeanPrefix(member.name(), "set");
    }

    private static boolean hasBeanPrefix(String name, String prefix) {
        return name.length() > prefix.length()
                && name.startsWith(prefix)
                && Character.isUpperCase(name.charAt(prefix.length()));
    }

    private static boolean isProjectionAccessorMethod(DeclFact member) {
        return member.kind() == DeclKind.METHOD
                && member.isAbstract()
                && !member.isStatic()
                && member.params().isEmpty()
                && member.returnType() != null
                && !member.returnType().fqName().equals("void");
    }
}

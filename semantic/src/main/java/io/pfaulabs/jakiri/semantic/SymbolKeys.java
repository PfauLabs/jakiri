package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ModifiersTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.ParamFact;
import io.pfaulabs.jakiri.semantic.Facts.TypeFact;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.Name;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Resolves canonical cross-unit symbol keys, erased type names, supertype/override chains,
/// annotations, and subtype queries against `javax.lang.model`.
@RequiredArgsConstructor
final class SymbolKeys {
    static final Set<String> NULLABLE_SIMPLE_NAMES = Set.of("Nullable", "CheckForNull");
    private static final Set<String> GENERATED_ANNOTATIONS = Set.of(
            "javax.annotation.processing.Generated",
            "javax.annotation.Generated",
            "jakarta.annotation.Generated",
            "lombok.Generated");

    private static final String NULL_SYMBOL_KEY = "\0";

    private final Trees trees;
    private final Elements elements;
    private final Types types;
    private final Map<Element, String> symbolKeyCache = new HashMap<>();
    private final Map<TypeMirror, String> erasedTypeCache = new HashMap<>();
    private final Map<String, @Nullable TypeMirror> erasedTargetTypeCache = new HashMap<>();
    private final Map<TypeElement, Boolean> throwableCauseCtorCache = new HashMap<>();
    private final Map<TypeElement, Map<Name, List<ExecutableElement>>> superMethodsByOwner = new HashMap<>();
    private final Map<TypeElement, List<String>> metaAnnotationCache = new HashMap<>();

    boolean isExplicit(Element el) {
        return elements.getOrigin(el) == Elements.Origin.EXPLICIT;
    }

    boolean isSyntheticMethod(
            ExecutableElement ee,
            TypeElement owner,
            List<AnnotationFact> annos,
            String displayName,
            long start,
            long end,
            SourceLocator locator) {
        if (!isExplicit(ee) || start < 0 || hasAnnotation(annos, "lombok.Generated")) {
            return true;
        }
        if (ee.getKind() == ElementKind.METHOD) {
            return !locator.hasMethodOrCtorHeader(start, end, displayName);
        }
        return ee.getKind() == ElementKind.CONSTRUCTOR
                && owner.getKind() != ElementKind.RECORD
                && !locator.hasMethodOrCtorHeader(start, end, displayName);
    }

    String executableKey(ExecutableElement ee) {
        return symbolKeyCache.computeIfAbsent(ee, k -> formatExecutableKey(ee));
    }

    String memberKey(Element el) {
        return symbolKeyCache.computeIfAbsent(el, k -> enclosingTypeFq(el) + "#" + el.getSimpleName());
    }

    @Nullable String symbolKey(@Nullable Element el) {
        if (el == null) {
            return null;
        }
        var cached = symbolKeyCache.get(el);
        if (cached != null) {
            return cached.equals(NULL_SYMBOL_KEY) ? null : cached;
        }
        var computed = computeSymbolKey(el);
        symbolKeyCache.put(el, computed == null ? NULL_SYMBOL_KEY : computed);
        return computed;
    }

    static String enclosingTypeFq(Element el) {
        return el.getEnclosingElement() instanceof TypeElement te
                ? te.getQualifiedName().toString()
                : "";
    }

    private @Nullable String computeSymbolKey(Element el) {
        return switch (el.getKind()) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION_TYPE ->
                ((TypeElement) el).getQualifiedName().toString();
            case METHOD, CONSTRUCTOR -> formatExecutableKey((ExecutableElement) el);
            case FIELD, ENUM_CONSTANT, RECORD_COMPONENT -> enclosingTypeFq(el) + "#" + el.getSimpleName();
            default -> null;
        };
    }

    private String formatExecutableKey(ExecutableElement ee) {
        var sb = new StringBuilder(enclosingTypeFq(ee))
                .append('#')
                .append(ee.getSimpleName())
                .append('(');
        var params = ee.getParameters();
        for (var i = 0; i < params.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(erasedTypeName(params.get(i).asType()));
        }
        return sb.append(')').toString();
    }

    String erasedTypeName(@Nullable TypeMirror mirror) {
        if (mirror == null) {
            return "";
        }
        var cached = erasedTypeCache.get(mirror);
        if (cached != null) {
            return cached;
        }
        var erased = types.erasure(mirror);
        var result = switch (erased.getKind()) {
            case BOOLEAN -> "boolean";
            case BYTE -> "byte";
            case SHORT -> "short";
            case INT -> "int";
            case LONG -> "long";
            case CHAR -> "char";
            case FLOAT -> "float";
            case DOUBLE -> "double";
            case VOID -> "void";
            case ARRAY -> erasedTypeName(((ArrayType) erased).getComponentType()) + "[]";
            case DECLARED ->
                ((DeclaredType) erased).asElement() instanceof TypeElement te
                        ? te.getQualifiedName().toString()
                        : erased.toString();
            default -> erased.toString();
        };
        erasedTypeCache.put(mirror, result);
        return result;
    }

    boolean hasMember(TypeElement type, Element member) {
        return member.getEnclosingElement() instanceof TypeElement owner
                && types.isSubtype(types.erasure(type.asType()), types.erasure(owner.asType()));
    }

    boolean isTypeSubtypeOf(String typeFqName, String targetFqName) {
        if (typeFqName.equals(targetFqName)) {
            return true;
        }
        var te = elements.getTypeElement(typeFqName);
        return te != null && isSubtypeOf(te.asType(), targetFqName);
    }

    boolean isSubtypeOf(@Nullable TypeMirror type, String targetFqName) {
        if (type == null) {
            return false;
        }
        var kind = type.getKind();
        if (kind != TypeKind.DECLARED && kind != TypeKind.TYPEVAR && kind != TypeKind.INTERSECTION) {
            return false;
        }
        var targetErased = resolveErasedTarget(targetFqName);
        if (targetErased == null) {
            return false;
        }
        return isSubtypeOfErased(type, targetErased, 0);
    }

    private @Nullable TypeMirror resolveErasedTarget(String targetFqName) {
        var targetErased = erasedTargetTypeCache.get(targetFqName);
        if (targetErased != null || erasedTargetTypeCache.containsKey(targetFqName)) {
            return targetErased;
        }
        var target = elements.getTypeElement(targetFqName);
        targetErased = target == null ? null : types.erasure(target.asType());
        erasedTargetTypeCache.put(targetFqName, targetErased);
        return targetErased;
    }

    private boolean isSubtypeOfErased(TypeMirror type, TypeMirror targetErased, int depth) {
        if (depth >= 8) {
            return false;
        }
        if (type instanceof IntersectionType it) {
            for (var bound : it.getBounds()) {
                if (isSubtypeOfErased(bound, targetErased, depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        if (type instanceof TypeVariable tv) {
            var upper = tv.getUpperBound();
            if (upper != null && upper.getKind() == TypeKind.INTERSECTION) {
                return isSubtypeOfErased(upper, targetErased, depth + 1);
            }
        }
        var erased = types.erasure(type);
        return erased != null && erased.getKind() == TypeKind.DECLARED && types.isSubtype(erased, targetErased);
    }

    record InheritedOverride(String fromDeclKey, String targetKey, String targetOwnerFq)
            implements Comparable<InheritedOverride> {
        @Override
        public int compareTo(InheritedOverride other) {
            int c = fromDeclKey.compareTo(other.fromDeclKey);
            if (c != 0) return c;
            return targetKey.compareTo(other.targetKey);
        }
    }

    List<InheritedOverride> collectInheritedInterfaceOverrides(TypeElement te) {
        if (te.getKind() == ElementKind.INTERFACE || te.getKind() == ElementKind.ANNOTATION_TYPE) {
            return List.of();
        }
        var superclasses = new ArrayList<TypeElement>();
        var seenClasses = new HashSet<TypeElement>();
        seenClasses.add(te);
        var cur = superclassElement(te);
        while (cur != null && !cur.getQualifiedName().contentEquals("java.lang.Object") && seenClasses.add(cur)) {
            superclasses.add(cur);
            cur = superclassElement(cur);
        }
        if (superclasses.isEmpty()) {
            return List.of();
        }
        var interfaces = new ArrayList<TypeElement>();
        var seenIfaces = new HashSet<TypeElement>();
        var ifaceQueue = new ArrayDeque<TypeElement>();
        enqueueDirectInterfaces(te, ifaceQueue);
        for (var sc : superclasses) {
            enqueueDirectInterfaces(sc, ifaceQueue);
        }
        while (!ifaceQueue.isEmpty()) {
            var iface = ifaceQueue.poll();
            if (!seenIfaces.add(iface)) {
                continue;
            }
            interfaces.add(iface);
            enqueueDirectInterfaces(iface, ifaceQueue);
        }
        if (interfaces.isEmpty()) {
            return List.of();
        }

        var directByName = new HashMap<Name, List<ExecutableElement>>();
        indexInheritableMethods(te, directByName);

        var superByName = new HashMap<Name, List<ExecutableElement>>();
        for (var sc : superclasses) {
            indexInheritableMethods(sc, superByName);
        }
        if (superByName.isEmpty()) {
            return List.of();
        }

        var result = new TreeSet<InheritedOverride>();
        for (var iface : interfaces) {
            for (var member : iface.getEnclosedElements()) {
                if (!isInheritableInstanceMethod(member)) {
                    continue;
                }
                var ifaceMethod = (ExecutableElement) member;
                var superCandidates = superByName.get(ifaceMethod.getSimpleName());
                if (superCandidates == null || superCandidates.isEmpty()) {
                    continue;
                }
                var directCandidates = directByName.get(ifaceMethod.getSimpleName());
                if (directCandidates != null && anyOverrides(directCandidates, ifaceMethod, te)) {
                    continue;
                }
                for (var baseMethod : superCandidates) {
                    if (elements.overrides(baseMethod, ifaceMethod, te)) {
                        if (baseMethod.getEnclosingElement() instanceof TypeElement baseOwner
                                && !elements.overrides(baseMethod, ifaceMethod, baseOwner)) {
                            result.add(new InheritedOverride(
                                    executableKey(baseMethod),
                                    executableKey(ifaceMethod),
                                    enclosingTypeFq(ifaceMethod)));
                        }
                        break;
                    }
                }
            }
        }
        return result.isEmpty() ? List.of() : List.copyOf(result);
    }

    boolean hidesSuperStaticMethod(ExecutableElement method) {
        if (method.getKind() != ElementKind.METHOD
                || !method.getModifiers().contains(Modifier.STATIC)
                || !(method.getEnclosingElement() instanceof TypeElement owner)
                || owner.getKind() == ElementKind.INTERFACE
                || owner.getKind() == ElementKind.ANNOTATION_TYPE) {
            return false;
        }
        var seen = new HashSet<TypeElement>();
        seen.add(owner);
        var cur = superclassElement(owner);
        while (cur != null && !cur.getQualifiedName().contentEquals("java.lang.Object") && seen.add(cur)) {
            for (var member : cur.getEnclosedElements()) {
                if (member instanceof ExecutableElement superMethod
                        && superMethod.getKind() == ElementKind.METHOD
                        && superMethod.getModifiers().contains(Modifier.STATIC)
                        && (superMethod.getModifiers().contains(Modifier.PUBLIC)
                                || superMethod.getModifiers().contains(Modifier.PROTECTED))
                        && superMethod.getSimpleName().equals(method.getSimpleName())
                        && elements.hides(method, superMethod)) {
                    return true;
                }
            }
            cur = superclassElement(cur);
        }
        return false;
    }

    boolean isOverriddenBetween(TypeElement startType, ExecutableElement targetEe) {
        if (!(targetEe.getEnclosingElement() instanceof TypeElement targetOwner)) {
            return false;
        }
        var seen = new HashSet<TypeElement>();
        var cur = startType;
        while (cur != null && !cur.equals(targetOwner) && seen.add(cur)) {
            for (var member : cur.getEnclosedElements()) {
                if (member instanceof ExecutableElement ee
                        && ee.getKind() == ElementKind.METHOD
                        && ee.getSimpleName().equals(targetEe.getSimpleName())
                        && elements.overrides(ee, targetEe, startType)) {
                    return true;
                }
            }
            cur = superclassElement(cur);
        }
        return false;
    }

    private boolean anyOverrides(List<ExecutableElement> candidates, ExecutableElement target, TypeElement type) {
        for (var candidate : candidates) {
            if (elements.overrides(candidate, target, type)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isInheritableInstanceMethod(Element member) {
        return member instanceof ExecutableElement ee
                && ee.getKind() == ElementKind.METHOD
                && !ee.getModifiers().contains(Modifier.STATIC)
                && !ee.getModifiers().contains(Modifier.PRIVATE);
    }

    private static void indexInheritableMethods(TypeElement type, Map<Name, List<ExecutableElement>> out) {
        for (var member : type.getEnclosedElements()) {
            if (isInheritableInstanceMethod(member)) {
                var ee = (ExecutableElement) member;
                out.computeIfAbsent(ee.getSimpleName(), k -> new ArrayList<>()).add(ee);
            }
        }
    }

    static @Nullable TypeElement superclassElement(TypeElement te) {
        return te.getSuperclass() instanceof DeclaredType dt && dt.asElement() instanceof TypeElement ste ? ste : null;
    }

    static void enqueueDirectInterfaces(TypeElement te, Deque<TypeElement> queue) {
        for (var iface : te.getInterfaces()) {
            if (iface instanceof DeclaredType dt && dt.asElement() instanceof TypeElement ite) {
                queue.add(ite);
            }
        }
    }

    List<String> collectOverriddenKeys(ExecutableElement method) {
        if (method.getKind() != ElementKind.METHOD || !(method.getEnclosingElement() instanceof TypeElement owner)) {
            return List.of();
        }
        var candidates = superMethodsOf(owner).get(method.getSimpleName());
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        var overridden = new TreeSet<String>();
        for (var superMethod : candidates) {
            if (elements.overrides(method, superMethod, owner)) {
                var k = symbolKey(superMethod);
                if (k != null) {
                    overridden.add(k);
                }
            }
        }
        return overridden.isEmpty() ? List.of() : List.copyOf(overridden);
    }

    private Map<Name, List<ExecutableElement>> superMethodsOf(TypeElement owner) {
        var cached = superMethodsByOwner.get(owner);
        if (cached != null) {
            return cached;
        }
        Map<Name, List<ExecutableElement>> byName = new HashMap<>();
        var visited = new HashSet<TypeElement>();
        var queue = new ArrayDeque<TypeMirror>(types.directSupertypes(owner.asType()));
        while (!queue.isEmpty()) {
            var superType = queue.poll();
            if (!(superType instanceof DeclaredType dt) || !(dt.asElement() instanceof TypeElement ste)) {
                continue;
            }
            if (!visited.add(ste)) {
                continue;
            }
            for (var member : ste.getEnclosedElements()) {
                if (member instanceof ExecutableElement superMethod && member.getKind() == ElementKind.METHOD) {
                    byName.computeIfAbsent(superMethod.getSimpleName(), k -> new ArrayList<>())
                            .add(superMethod);
                }
            }
            queue.addAll(types.directSupertypes(superType));
        }
        superMethodsByOwner.put(owner, byName);
        return byName;
    }

    List<String> directSupertypesOf(TypeElement te) {
        var supers = new TreeSet<String>();
        for (var st : types.directSupertypes(te.asType())) {
            if (st instanceof DeclaredType dt && dt.asElement() instanceof TypeElement ste) {
                var qn = ste.getQualifiedName().toString();
                if (!qn.equals("java.lang.Object") && !qn.equals("java.lang.Record") && !qn.equals("java.lang.Enum")) {
                    supers.add(qn);
                }
            }
        }
        return List.copyOf(supers);
    }

    /// The supertypes that only others of its supertypes name, except for those of Java. A class of a
    /// library may stand between a class of the program and the one that its framework looks for.
    List<String> indirectSupertypesOf(TypeElement te) {
        var found = new TreeSet<String>();
        var pending = new ArrayDeque<TypeMirror>(types.directSupertypes(te.asType()));
        while (!pending.isEmpty()) {
            for (var type : types.directSupertypes(pending.remove())) {
                if (type instanceof DeclaredType declared
                        && declared.asElement() instanceof TypeElement element
                        && !element.getQualifiedName().toString().startsWith("java.")
                        && found.add(element.getQualifiedName().toString())) {
                    pending.add(type);
                }
            }
        }
        return List.copyOf(found);
    }

    boolean hasThrowableCauseConstructor(TypeMirror tm) {
        if (!(tm instanceof DeclaredType dt) || !(dt.asElement() instanceof TypeElement te)) {
            return false;
        }
        var cached = throwableCauseCtorCache.get(te);
        if (cached != null) {
            return cached;
        }
        var found = false;
        for (var member : te.getEnclosedElements()) {
            if (member instanceof ExecutableElement ctor && member.getKind() == ElementKind.CONSTRUCTOR) {
                for (var param : ctor.getParameters()) {
                    if (isSubtypeOf(param.asType(), "java.lang.Throwable")) {
                        found = true;
                        break;
                    }
                }
                if (found) break;
            }
        }
        throwableCauseCtorCache.put(te, found);
        return found;
    }

    boolean isUncheckedException(TypeMirror tm) {
        return isSubtypeOf(tm, "java.lang.RuntimeException") || isSubtypeOf(tm, "java.lang.Error");
    }

    TypeFact toTypeFact(TypeMirror mirror, @Nullable ModifiersTree mods, SourceLocator locator) {
        var fq = erasedTypeName(mirror);
        var isNullable = hasNullableTypeAnnotation(mirror);
        Facts.Pos nullablePos = null;
        // For TYPE_USE `@Nullable String[]`, the annotation sits on the array component type, NOT the array itself.
        var arrayComponentNullable = mirror instanceof ArrayType at && hasNullableOnArrayComponent(at);
        if (mods != null && !arrayComponentNullable) {
            for (var at : mods.getAnnotations()) {
                if (NULLABLE_SIMPLE_NAMES.contains(simpleTreeName(at.getAnnotationType()))) {
                    isNullable = true;
                    nullablePos = locator.treePos(at);
                }
            }
        }
        var rawText =
                mirror instanceof DeclaredType dt && !dt.getTypeArguments().isEmpty() ? mirror.toString() : fq;
        return new TypeFact(
                fq,
                rawText,
                isNullable,
                nullablePos,
                fq.equals("java.util.Optional"),
                mirror.getKind().isPrimitive());
    }

    private static boolean hasNullableOnArrayComponent(ArrayType at) {
        TypeMirror cur = at.getComponentType();
        while (cur instanceof ArrayType nested) {
            if (hasNullableTypeAnnotation(cur)) return true;
            cur = nested.getComponentType();
        }
        return hasNullableTypeAnnotation(cur);
    }

    List<AnnotationFact> extractAnnotations(@Nullable ModifiersTree mods, Element el, TreePath declPath) {
        var result = new ArrayList<AnnotationFact>();
        if (mods == null) {
            return result;
        }
        var modsPath = new TreePath(declPath, mods);
        for (var at : mods.getAnnotations()) {
            var simple = simpleTreeName(at.getAnnotationType());
            var fq = simple;
            var meta = List.<String>of();
            var te = resolveAnnotationType(at, modsPath, el, simple);
            if (te != null) {
                fq = te.getQualifiedName().toString();
                meta = extractMetaAnnotations(te);
            }
            var attrStrings = extractAnnotationAttrStrings(at);
            result.add(new AnnotationFact(fq, simple, meta, attrStrings, settings(at)));
        }
        return result;
    }

    private @Nullable TypeElement resolveAnnotationType(
            AnnotationTree at, TreePath modsPath, Element el, String simple) {
        var tm = trees.getTypeMirror(new TreePath(modsPath, at));
        if (tm != null
                && tm.getKind() == TypeKind.DECLARED
                && tm instanceof DeclaredType dt
                && dt.asElement() instanceof TypeElement te) {
            return te;
        }
        var rawName = at.getAnnotationType().toString();
        TypeElement simpleMatch = null;
        for (var mirror : el.getAnnotationMirrors()) {
            var annType = mirror.getAnnotationType();
            if (annType.getKind() == TypeKind.DECLARED && annType.asElement() instanceof TypeElement te) {
                if (te.getQualifiedName().contentEquals(rawName)) {
                    return te;
                }
                if (simpleMatch == null && te.getSimpleName().contentEquals(simple)) {
                    simpleMatch = te;
                }
            }
        }
        return simpleMatch;
    }

    private List<String> extractMetaAnnotations(TypeElement annotationType) {
        var cached = metaAnnotationCache.get(annotationType);
        if (cached != null) {
            return cached;
        }
        var found = new TreeSet<String>();
        var visited = new HashSet<String>();
        visited.add(annotationType.getQualifiedName().toString());
        collectMetaAnnotations(annotationType, visited, found, 0);
        var result = found.isEmpty() ? List.<String>of() : List.copyOf(found);
        metaAnnotationCache.put(annotationType, result);
        return result;
    }

    private static void collectMetaAnnotations(TypeElement current, Set<String> visited, Set<String> found, int depth) {
        if (depth >= 6) {
            return;
        }
        for (var mirror : current.getAnnotationMirrors()) {
            if (!(mirror.getAnnotationType().asElement() instanceof TypeElement metaTe)) {
                continue;
            }
            var fq = metaTe.getQualifiedName().toString();
            if (fq.isEmpty() || fq.startsWith("java.lang.annotation.") || !visited.add(fq)) {
                continue;
            }
            found.add(fq);
            collectMetaAnnotations(metaTe, visited, found, depth + 1);
        }
    }

    private static List<String> settings(AnnotationTree at) {
        return at.getArguments().stream()
                .filter(arg -> !(value(arg) instanceof LiteralTree literal && literal.getValue() instanceof String))
                .map(Object::toString)
                .toList();
    }

    private static ExpressionTree value(ExpressionTree argument) {
        return argument instanceof AssignmentTree assign ? assign.getExpression() : argument;
    }

    static Map<String, List<String>> extractAnnotationAttrStrings(AnnotationTree at) {
        if (at.getArguments().isEmpty()) {
            return Map.of();
        }
        var byAttr = new TreeMap<String, List<String>>();
        for (var arg : at.getArguments()) {
            String attrName;
            ExpressionTree rhs;
            if (arg instanceof AssignmentTree assign) {
                attrName = assign.getVariable().toString();
                rhs = assign.getExpression();
            } else {
                attrName = "value";
                rhs = arg;
            }
            if (rhs instanceof LiteralTree lt && lt.getValue() instanceof String s) {
                byAttr.computeIfAbsent(attrName, k -> new ArrayList<>()).add(s);
            } else if (rhs instanceof NewArrayTree nat && nat.getInitializers() != null) {
                for (var init : nat.getInitializers()) {
                    if (init instanceof LiteralTree lt && lt.getValue() instanceof String s) {
                        byAttr.computeIfAbsent(attrName, k -> new ArrayList<>()).add(s);
                    }
                }
            }
        }
        return Collections.unmodifiableMap(byAttr);
    }

    static List<String> extractAnnotationStringArgs(AnnotationTree at) {
        var attrStrings = extractAnnotationAttrStrings(at);
        if (attrStrings.isEmpty()) {
            return List.of();
        }
        var vals = new ArrayList<String>();
        for (var list : attrStrings.values()) {
            vals.addAll(list);
        }
        return List.copyOf(vals);
    }

    List<ParamFact> extractParameters(
            MethodTree node,
            ExecutableElement ee,
            TreePath methodPath,
            SourceLocator locator,
            ConstantFlowAnalyzer.ParamFlow flow) {
        var paramTrees = node.getParameters();
        var paramEls = ee.getParameters();
        var count = Math.min(paramTrees.size(), paramEls.size());
        var params = new ArrayList<ParamFact>(count);
        for (var i = 0; i < count; i++) {
            var pt = paramTrees.get(i);
            var pe = paramEls.get(i);
            var paramAnnos = extractAnnotations(pt.getModifiers(), pe, new TreePath(methodPath, pt));
            params.add(new ParamFact(
                    pe.getSimpleName().toString(),
                    i,
                    toTypeFact(pe.asType(), pt.getModifiers(), locator),
                    locator.treePos(pt),
                    paramAnnos,
                    flow.branchesOf(i)));
        }
        return params;
    }

    static DeclKind declKindOf(TypeElement te) {
        return switch (te.getKind()) {
            case INTERFACE -> DeclKind.INTERFACE;
            case ENUM -> DeclKind.ENUM;
            case RECORD -> DeclKind.RECORD;
            case ANNOTATION_TYPE -> DeclKind.ANNOTATION;
            default -> DeclKind.CLASS;
        };
    }

    static @Nullable RecordComponentElement findRecordComponent(TypeElement owner, Name name) {
        for (var rc : owner.getRecordComponents()) {
            if (rc.getSimpleName().equals(name)) {
                return rc;
            }
        }
        return null;
    }

    static Visibility visibilityOf(Set<Modifier> modifiers) {
        if (modifiers.contains(Modifier.PUBLIC)) return Visibility.PUBLIC;
        if (modifiers.contains(Modifier.PROTECTED)) return Visibility.PROTECTED;
        if (modifiers.contains(Modifier.PRIVATE)) return Visibility.PRIVATE;
        return Visibility.PACKAGE;
    }

    private static boolean hasNullableTypeAnnotation(TypeMirror mirror) {
        for (var am : mirror.getAnnotationMirrors()) {
            if (NULLABLE_SIMPLE_NAMES.contains(
                    am.getAnnotationType().asElement().getSimpleName().toString())) {
                return true;
            }
        }
        return false;
    }

    static boolean hasAnnotation(List<AnnotationFact> annos, String fqName) {
        var simple = simpleName(fqName);
        for (var a : annos) {
            if (a.fqName().equals(fqName) || a.simpleName().equals(simple)) {
                return true;
            }
        }
        return false;
    }

    static boolean hasAnyAnnotation(List<AnnotationFact> annos, Set<String> fqNames) {
        for (var a : annos) {
            if (fqNames.contains(a.fqName())) {
                return true;
            }
        }
        return false;
    }

    static boolean hasGeneratedAnnotation(List<AnnotationFact> annos) {
        return hasAnyAnnotation(annos, GENERATED_ANNOTATIONS);
    }

    static String simpleTreeName(Tree t) {
        return switch (t) {
            case IdentifierTree id -> id.getName().toString();
            case MemberSelectTree ms -> ms.getIdentifier().toString();
            default -> simpleName(t.toString());
        };
    }

    static String simpleName(String fq) {
        var idx = fq.lastIndexOf('.');
        return idx >= 0 ? fq.substring(idx + 1) : fq;
    }

    /// Heuristic package extraction from a dot-separated qualified type name without symbol lookup:
    /// treats leading lowercase-initial segments as the package and stops at the first uppercase-initial
    /// type name (so nested types like `com.acme.Outer.Inner` yield `com.acme`).
    static String packageFromFqName(String fq) {
        var len = fq.length();
        var start = 0;
        var pkgEnd = 0;
        while (start < len) {
            var dot = fq.indexOf('.', start);
            var end = dot >= 0 ? dot : len;
            if (end == start || Character.isUpperCase(fq.charAt(start))) {
                break;
            }
            pkgEnd = end;
            if (dot < 0) {
                break;
            }
            start = dot + 1;
        }
        return pkgEnd == 0 ? "" : fq.substring(0, pkgEnd);
    }
}

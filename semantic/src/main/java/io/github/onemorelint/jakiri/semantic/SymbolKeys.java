package io.github.onemorelint.jakiri.semantic;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.ModifiersTree;
import com.sun.source.tree.NewArrayTree;
import io.github.onemorelint.jakiri.semantic.Facts.AnnotationFact;
import io.github.onemorelint.jakiri.semantic.Facts.TypeFact;
import io.github.onemorelint.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import lombok.RequiredArgsConstructor;

/**
 * Resolves canonical cross-unit symbol keys, erased type names, supertype/override chains,
 * annotations, and subtype queries against {@code javax.lang.model}.
 */
@RequiredArgsConstructor
final class SymbolKeys {
    static final Set<String> NULLABLE_SIMPLE_NAMES = Set.of("Nullable", "CheckForNull");

    private final Elements elements;
    private final Types types;

    boolean isExplicit(Element el) {
        return elements.getOrigin(el) == Elements.Origin.EXPLICIT;
    }

    String symbolKey(Element el) {
        if (el == null) {
            return null;
        }
        return switch (el.getKind()) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION_TYPE -> ((TypeElement) el).getQualifiedName().toString();
            case METHOD, CONSTRUCTOR -> {
                var ee = (ExecutableElement) el;
                var owner = ee.getEnclosingElement() instanceof TypeElement te
                        ? te.getQualifiedName().toString() : "";
                var sb = new StringBuilder(owner).append('#').append(ee.getSimpleName()).append('(');
                var params = ee.getParameters();
                for (var i = 0; i < params.size(); i++) {
                    if (i > 0) sb.append(',');
                    sb.append(erasedTypeName(params.get(i).asType()));
                }
                yield sb.append(')').toString();
            }
            case FIELD, ENUM_CONSTANT, RECORD_COMPONENT -> {
                var owner = el.getEnclosingElement() instanceof TypeElement te
                        ? te.getQualifiedName().toString() : "";
                yield owner + "#" + el.getSimpleName();
            }
            default -> null;
        };
    }

    String erasedTypeName(TypeMirror mirror) {
        if (mirror == null) {
            return "";
        }
        var erased = types.erasure(mirror);
        return switch (erased.getKind()) {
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
            case DECLARED -> ((DeclaredType) erased).asElement() instanceof TypeElement te
                    ? te.getQualifiedName().toString() : erased.toString();
            default -> erased.toString();
        };
    }

    boolean isSubtypeOf(TypeMirror type, String targetFqName) {
        if (type == null || type.getKind() != TypeKind.DECLARED) {
            return false;
        }
        var target = elements.getTypeElement(targetFqName);
        if (target == null) {
            return false;
        }
        return types.isSubtype(types.erasure(type), types.erasure(target.asType()));
    }

    List<String> collectOverriddenKeys(ExecutableElement method) {
        if (method.getKind() != ElementKind.METHOD || !(method.getEnclosingElement() instanceof TypeElement owner)) {
            return List.of();
        }
        var overridden = new TreeSet<String>();
        var visited = new TreeSet<String>();
        var queue = new ArrayDeque<TypeMirror>(types.directSupertypes(owner.asType()));
        while (!queue.isEmpty()) {
            var superType = queue.poll();
            if (!(superType instanceof DeclaredType dt) || !(dt.asElement() instanceof TypeElement ste)) {
                continue;
            }
            var superName = ste.getQualifiedName().toString();
            if (!visited.add(superName)) {
                continue;
            }
            for (var member : ste.getEnclosedElements()) {
                if (member instanceof ExecutableElement superMethod
                        && member.getKind() == ElementKind.METHOD
                        && superMethod.getSimpleName().equals(method.getSimpleName())
                        && elements.overrides(method, superMethod, owner)) {
                    var k = symbolKey(superMethod);
                    if (k != null) {
                        overridden.add(k);
                    }
                }
            }
            queue.addAll(types.directSupertypes(superType));
        }
        return List.copyOf(overridden);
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

    boolean hasThrowableCauseConstructor(TypeMirror tm) {
        if (!(tm instanceof DeclaredType dt) || !(dt.asElement() instanceof TypeElement te)) {
            return false;
        }
        for (var member : te.getEnclosedElements()) {
            if (member instanceof ExecutableElement ctor && member.getKind() == ElementKind.CONSTRUCTOR) {
                for (var param : ctor.getParameters()) {
                    if (isSubtypeOf(param.asType(), "java.lang.Throwable")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    boolean isUncheckedException(TypeMirror tm) {
        return isSubtypeOf(tm, "java.lang.RuntimeException") || isSubtypeOf(tm, "java.lang.Error");
    }

    TypeFact toTypeFact(TypeMirror mirror, ModifiersTree mods, SourceLocator locator) {
        var fq = erasedTypeName(mirror);
        var isNullable = hasNullableTypeAnnotation(mirror);
        Facts.Pos nullablePos = null;
        // For TYPE_USE `@Nullable String[]`, the annotation sits on the array component type, NOT the array itself.
        var arrayComponentNullable = mirror instanceof ArrayType at && hasNullableOnArrayComponent(at);
        if (mods != null && !arrayComponentNullable) {
            for (var at : mods.getAnnotations()) {
                if (NULLABLE_SIMPLE_NAMES.contains(simpleName(at.getAnnotationType().toString()))) {
                    isNullable = true;
                    nullablePos = locator.treePos(at);
                }
            }
        }
        return new TypeFact(
                fq,
                mirror == null ? "" : mirror.toString(),
                isNullable,
                nullablePos,
                fq.equals("java.util.Optional"),
                mirror != null && mirror.getKind().isPrimitive(),
                mirror != null && mirror.getKind() == TypeKind.VOID
        );
    }

    private static boolean hasNullableOnArrayComponent(ArrayType at) {
        TypeMirror cur = at.getComponentType();
        while (cur instanceof ArrayType nested) {
            if (hasNullableTypeAnnotation(cur)) return true;
            cur = nested.getComponentType();
        }
        return hasNullableTypeAnnotation(cur);
    }

    List<AnnotationFact> extractAnnotations(ModifiersTree mods, Element el, SourceLocator locator) {
        var result = new ArrayList<AnnotationFact>();
        if (mods == null) {
            return result;
        }
        var treeList = mods.getAnnotations();
        var mirrors = el.getAnnotationMirrors();
        for (var i = 0; i < treeList.size(); i++) {
            var at = treeList.get(i);
            var simple = simpleName(at.getAnnotationType().toString());
            var fq = simple;
            if (i < mirrors.size() && mirrors.get(i).getAnnotationType().asElement() instanceof TypeElement te) {
                fq = te.getQualifiedName().toString();
            }
            result.add(new AnnotationFact(fq, simple, locator.treePos(at), extractAnnotationStringArgs(at)));
        }
        return result;
    }

    static List<String> extractAnnotationStringArgs(AnnotationTree at) {
        var vals = new ArrayList<String>();
        for (var arg : at.getArguments()) {
            ExpressionTree rhs = arg instanceof AssignmentTree assign ? assign.getExpression() : arg;
            if (rhs instanceof LiteralTree lt && lt.getValue() instanceof String s) {
                vals.add(s);
            } else if (rhs instanceof NewArrayTree nat && nat.getInitializers() != null) {
                for (var init : nat.getInitializers()) {
                    if (init instanceof LiteralTree lt && lt.getValue() instanceof String s) {
                        vals.add(s);
                    }
                }
            }
        }
        return vals;
    }

    static Visibility visibilityOf(Set<Modifier> modifiers) {
        if (modifiers.contains(Modifier.PUBLIC)) return Visibility.PUBLIC;
        if (modifiers.contains(Modifier.PROTECTED)) return Visibility.PROTECTED;
        if (modifiers.contains(Modifier.PRIVATE)) return Visibility.PRIVATE;
        return Visibility.PACKAGE;
    }

    static boolean hasNullableTypeAnnotation(TypeMirror mirror) {
        if (mirror == null) return false;
        for (var am : mirror.getAnnotationMirrors()) {
            if (NULLABLE_SIMPLE_NAMES.contains(am.getAnnotationType().asElement().getSimpleName().toString())) {
                return true;
            }
        }
        return false;
    }

    static boolean hasNullableAnnotation(Element el) {
        if (el == null) return false;
        for (var am : el.getAnnotationMirrors()) {
            if (NULLABLE_SIMPLE_NAMES.contains(am.getAnnotationType().asElement().getSimpleName().toString())) {
                return true;
            }
        }
        return hasNullableTypeAnnotation(el.asType());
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
        for (var a : annos) {
            if (a.fqName().equals("javax.annotation.processing.Generated")
                    || a.fqName().equals("javax.annotation.Generated")
                    || a.fqName().equals("jakarta.annotation.Generated")
                    || a.fqName().equals("lombok.Generated")) {
                return true;
            }
        }
        return false;
    }

    static String simpleName(String fq) {
        var idx = fq.lastIndexOf('.');
        return idx >= 0 ? fq.substring(idx + 1) : fq;
    }

    static String packageFromFqName(String fq) {
        var sb = new StringBuilder();
        for (var part : fq.split("\\.")) {
            if (part.isEmpty() || Character.isUpperCase(part.charAt(0))) {
                break;
            }
            if (!sb.isEmpty()) sb.append('.');
            sb.append(part);
        }
        return sb.toString();
    }
}

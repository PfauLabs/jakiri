package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.BuilderCandidateFact;
import io.pfaulabs.jakiri.semantic.Facts.FieldStructureFact;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * Matches hand-written boilerplate {@code equals}/{@code hashCode}/{@code toString} methods and
 * nested {@code static} {@code *Builder} classes for {@link ClassBoilerplateAnalyzer}.
 */
@RequiredArgsConstructor
final class BoilerplateMethodMatcher {
    private static final Set<String> EQUALS_ALLOWED_METHODS = Set.of(
            "equals", "deepEquals", "compare", "getClass"
    );
    private static final Set<String> HASHCODE_ALLOWED_METHODS = Set.of(
            "hash", "hashCode", "deepHashCode", "doubleToLongBits", "floatToIntBits"
    );
    private static final Set<String> TOSTRING_ALLOWED_OWNERS = Set.of(
            "java.lang.String", "java.lang.StringBuilder", "java.lang.StringBuffer",
            "java.util.StringJoiner", "java.util.Arrays", "java.util.Objects", "java.lang.Object"
    );

    private final Trees trees;
    private final SymbolKeys symbols;

    boolean isHandWrittenField(VariableTree vt, VariableElement ve, List<AnnotationFact> annos, SourceLocator locator) {
        return symbols.isExplicit(ve)
                && !SymbolKeys.hasAnnotation(annos, "lombok.Generated")
                && locator.hasFieldDeclaration(locator.startOffset(vt), locator.endOffset(vt), ve.getSimpleName().toString());
    }

    boolean isHandWrittenMethodOrCtor(
            MethodTree mt, ExecutableElement ee, List<AnnotationFact> annos, String displayName, SourceLocator locator
    ) {
        return symbols.isExplicit(ee)
                && !SymbolKeys.hasAnnotation(annos, "lombok.Generated")
                && locator.hasMethodOrCtorHeader(locator.startOffset(mt), locator.endOffset(mt), displayName);
    }

    boolean isEqualsSignature(ExecutableElement ee) {
        return ee.getSimpleName().contentEquals("equals")
                && ee.getReturnType().getKind() == TypeKind.BOOLEAN
                && ee.getParameters().size() == 1
                && symbols.erasedTypeName(ee.getParameters().get(0).asType()).equals("java.lang.Object");
    }

    static boolean isHashCodeSignature(ExecutableElement ee) {
        return ee.getSimpleName().contentEquals("hashCode")
                && ee.getReturnType().getKind() == TypeKind.INT
                && ee.getParameters().isEmpty();
    }

    boolean isToStringSignature(ExecutableElement ee) {
        return ee.getSimpleName().contentEquals("toString")
                && ee.getParameters().isEmpty()
                && symbols.erasedTypeName(ee.getReturnType()).equals("java.lang.String");
    }

    boolean isBoilerplateEquals(
            MethodTree mt, TreePath methodPath, TypeElement owner, List<FieldStructureFact> instanceFields
    ) {
        var expectedFields = nonTransientFieldNames(instanceFields);
        if (expectedFields.isEmpty()) return false;
        var scanner = new EqualsBodyScanner(owner, owner.getQualifiedName().toString());
        scanner.scan(new TreePath(methodPath, mt.getBody()), null);
        return !scanner.disallowed && scanner.hasTypeCheck && scanner.referencedFields.containsAll(expectedFields);
    }

    boolean isBoilerplateHashCode(
            MethodTree mt, TreePath methodPath, TypeElement owner, List<FieldStructureFact> instanceFields
    ) {
        var expectedFields = nonTransientFieldNames(instanceFields);
        if (expectedFields.isEmpty()) return false;
        var scanner = new HashCodeBodyScanner(owner);
        scanner.scan(new TreePath(methodPath, mt.getBody()), null);
        return !scanner.disallowed && scanner.referencedFields.containsAll(expectedFields);
    }

    boolean isBoilerplateToString(
            MethodTree mt, TreePath methodPath, TypeElement owner, List<FieldStructureFact> instanceFields
    ) {
        var expectedFields = nonTransientFieldNames(instanceFields);
        if (expectedFields.isEmpty()) return false;
        var scanner = new ToStringBodyScanner(owner, owner.getSimpleName().toString(), expectedFields);
        scanner.scan(new TreePath(methodPath, mt.getBody()), null);
        return !scanner.disallowed
                && scanner.hasClassName
                && !scanner.referencedFields.isEmpty()
                && scanner.labeledFields.containsAll(scanner.referencedFields)
                && scanner.referencedFields.size() >= (expectedFields.size() + 1) / 2;
    }

    BuilderCandidateFact detectBuilderCandidate(
            ClassTree nestedCt, TreePath nestedPath, TypeElement nestedTe,
            TypeElement enclosingTe, List<FieldStructureFact> enclosingFields, SourceLocator locator
    ) {
        if (!isExplicitStaticBuilderClass(nestedCt, nestedTe, locator) || enclosingFields.size() < 2) {
            return null;
        }
        var fieldMatch = collectBuilderFields(nestedCt, nestedPath, enclosingFields, locator);
        if (fieldMatch.matchingCount() < 2) return null;

        var methodMatch = scanBuilderMethods(nestedCt, nestedPath, nestedTe, enclosingTe, fieldMatch.fields(), locator);
        if (methodMatch.setterCount() < 2 || !methodMatch.hasBuild()) return null;

        var builderName = nestedTe.getSimpleName().toString();
        return new BuilderCandidateFact(
                symbols.symbolKey(nestedTe), builderName, locator.namePos(nestedCt, builderName),
                fieldMatch.matchingCount(), methodMatch.setterCount()
        );
    }

    private boolean isExplicitStaticBuilderClass(ClassTree nestedCt, TypeElement nestedTe, SourceLocator locator) {
        if (nestedTe.getKind() != ElementKind.CLASS
                || nestedTe.getModifiers().contains(Modifier.ABSTRACT)
                || !nestedTe.getModifiers().contains(Modifier.STATIC)) {
            return false;
        }
        var builderName = nestedTe.getSimpleName().toString();
        if (!builderName.endsWith("Builder")) return false;
        var annos = symbols.extractAnnotations(nestedCt.getModifiers(), nestedTe);
        return symbols.isExplicit(nestedTe)
                && !SymbolKeys.hasAnnotation(annos, "lombok.Generated")
                && locator.hasClassHeader(locator.startOffset(nestedCt), locator.endOffset(nestedCt), builderName);
    }

    private BuilderFields collectBuilderFields(
            ClassTree nestedCt, TreePath nestedPath, List<FieldStructureFact> enclosingFields, SourceLocator locator
    ) {
        var enclosingTypes = new HashMap<String, String>(enclosingFields.size() * 2);
        for (var f : enclosingFields) enclosingTypes.put(f.name(), f.typeFq());

        var builderFields = new HashMap<String, VariableElement>();
        var matchingCount = 0;
        for (var m : nestedCt.getMembers()) {
            if (!(m instanceof VariableTree vt)) continue;
            var mp = new TreePath(nestedPath, vt);
            if (!(trees.getElement(mp) instanceof VariableElement ve)
                    || ve.getKind() != ElementKind.FIELD
                    || ve.getModifiers().contains(Modifier.STATIC)
                    || !isHandWrittenField(vt, ve, symbols.extractAnnotations(vt.getModifiers(), ve), locator)) {
                continue;
            }
            var name = ve.getSimpleName().toString();
            builderFields.put(name, ve);
            if (symbols.erasedTypeName(ve.asType()).equals(enclosingTypes.get(name))) {
                matchingCount++;
            }
        }
        return new BuilderFields(builderFields, matchingCount);
    }

    private BuilderMethods scanBuilderMethods(
            ClassTree nestedCt, TreePath nestedPath, TypeElement nestedTe,
            TypeElement enclosingTe, Map<String, VariableElement> builderFields, SourceLocator locator
    ) {
        var builderFq = nestedTe.getQualifiedName().toString();
        var enclosingFq = enclosingTe.getQualifiedName().toString();
        var setterCount = 0;
        var hasBuild = false;

        for (var m : nestedCt.getMembers()) {
            if (!(m instanceof MethodTree mt)) continue;
            var mp = new TreePath(nestedPath, mt);
            if (!(trees.getElement(mp) instanceof ExecutableElement ee)
                    || ee.getKind() != ElementKind.METHOD
                    || ee.getModifiers().contains(Modifier.STATIC)
                    || mt.getBody() == null) {
                continue;
            }
            var name = ee.getSimpleName().toString();
            if (!isHandWrittenMethodOrCtor(mt, ee, symbols.extractAnnotations(mt.getModifiers(), ee), name, locator)) {
                continue;
            }
            if (name.equals("build") && ee.getParameters().isEmpty()
                    && symbols.erasedTypeName(ee.getReturnType()).equals(enclosingFq)) {
                hasBuild = true;
            } else if (ee.getParameters().size() == 1
                    && symbols.erasedTypeName(ee.getReturnType()).equals(builderFq)
                    && isBuilderSetter(mt, mp, ee, nestedTe, builderFields)) {
                setterCount++;
            }
        }
        return new BuilderMethods(setterCount, hasBuild);
    }

    VariableElement resolveOwnInstanceField(ExpressionTree expr, TreePath parentPath, TypeElement owner) {
        if (expr instanceof IdentifierTree id) {
            return ownInstanceFieldAt(new TreePath(parentPath, id), owner);
        }
        if (expr instanceof MemberSelectTree ms
                && ms.getExpression() instanceof IdentifierTree recv
                && recv.getName().contentEquals("this")) {
            return ownInstanceFieldAt(new TreePath(parentPath, ms), owner);
        }
        return null;
    }

    boolean resolvesToElement(ExpressionTree expr, TreePath exprPath, Element expected) {
        if (expr instanceof ParenthesizedTree pt) {
            return resolvesToElement(pt.getExpression(), new TreePath(exprPath, pt.getExpression()), expected);
        }
        return expected.equals(trees.getElement(exprPath));
    }

    private VariableElement ownInstanceFieldAt(TreePath path, TypeElement owner) {
        if (trees.getElement(path) instanceof VariableElement ve
                && ve.getKind() == ElementKind.FIELD
                && !ve.getModifiers().contains(Modifier.STATIC)
                && owner.equals(ve.getEnclosingElement())) {
            return ve;
        }
        return null;
    }

    private boolean isBuilderSetter(
            MethodTree mt, TreePath methodPath, ExecutableElement ee,
            TypeElement builderTe, Map<String, VariableElement> builderFields
    ) {
        var stmts = mt.getBody().getStatements();
        if (stmts.size() != 2
                || !(stmts.get(0) instanceof ExpressionStatementTree est)
                || !(est.getExpression() instanceof AssignmentTree at)
                || !(stmts.get(1) instanceof ReturnTree rt)
                || !(rt.getExpression() instanceof IdentifierTree retId)
                || !retId.getName().contentEquals("this")) {
            return false;
        }
        var bodyPath = new TreePath(methodPath, mt.getBody());
        var atPath = new TreePath(new TreePath(bodyPath, est), at);
        var fieldEl = resolveOwnInstanceField(at.getVariable(), atPath, builderTe);
        return fieldEl != null
                && builderFields.containsKey(fieldEl.getSimpleName().toString())
                && resolvesToElement(at.getExpression(), new TreePath(atPath, at.getExpression()), ee.getParameters().get(0));
    }

    private static boolean containsFieldLabel(String literal, String fieldName) {
        var needle = fieldName + "=";
        var idx = literal.indexOf(needle);
        while (idx >= 0) {
            if (idx == 0 || !Character.isJavaIdentifierPart(literal.charAt(idx - 1))) {
                return true;
            }
            idx = literal.indexOf(needle, idx + 1);
        }
        return false;
    }

    private static Set<String> nonTransientFieldNames(List<FieldStructureFact> fields) {
        var names = new HashSet<String>();
        for (var f : fields) {
            if (!f.isTransient()) names.add(f.name());
        }
        return names;
    }

    private record BuilderFields(Map<String, VariableElement> fields, int matchingCount) {}

    private record BuilderMethods(int setterCount, boolean hasBuild) {}

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private class BoilerplateBodyScanner extends TreePathScanner<Void, Void> {
        private final TypeElement owner;
        private final boolean forbidNewClass;
        private final boolean forbidFieldWrite;
        final Set<String> referencedFields = new HashSet<>();
        boolean disallowed;

        @Override
        public Void scan(Tree tree, Void p) {
            if (disallowed) return null;
            if (tree instanceof ForLoopTree
                    || tree instanceof EnhancedForLoopTree
                    || tree instanceof WhileLoopTree
                    || tree instanceof DoWhileLoopTree
                    || tree instanceof TryTree
                    || tree instanceof ThrowTree
                    || tree instanceof LambdaExpressionTree
                    || (forbidNewClass && tree instanceof NewClassTree)) {
                disallowed = true;
                return null;
            }
            return super.scan(tree, p);
        }

        @Override
        public Void visitAssignment(AssignmentTree n, Void p) {
            if (forbidFieldWrite && resolveOwnInstanceField(n.getVariable(), getCurrentPath(), owner) != null) {
                disallowed = true;
                return null;
            }
            return super.visitAssignment(n, p);
        }

        @Override
        public Void visitIdentifier(IdentifierTree n, Void p) {
            recordField(getCurrentPath());
            return super.visitIdentifier(n, p);
        }

        @Override
        public Void visitMemberSelect(MemberSelectTree n, Void p) {
            recordField(getCurrentPath());
            return super.visitMemberSelect(n, p);
        }

        private void recordField(TreePath path) {
            var ve = ownInstanceFieldAt(path, owner);
            if (ve != null) referencedFields.add(ve.getSimpleName().toString());
        }
    }

    private final class EqualsBodyScanner extends BoilerplateBodyScanner {
        private final String ownerFq;
        boolean hasTypeCheck;

        EqualsBodyScanner(TypeElement owner, String ownerFq) {
            super(owner, true, true);
            this.ownerFq = ownerFq;
        }

        @Override
        public Void visitInstanceOf(InstanceOfTree n, Void p) {
            var targetTree = n.getType() != null
                    ? n.getType()
                    : (n.getPattern() instanceof BindingPatternTree bp ? bp.getVariable() : null);
            if (targetTree != null) {
                var tm = trees.getTypeMirror(new TreePath(getCurrentPath(), targetTree));
                if (tm != null && symbols.erasedTypeName(tm).equals(ownerFq)) hasTypeCheck = true;
            }
            return super.visitInstanceOf(n, p);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                var name = ee.getSimpleName().toString();
                if (name.equals("getClass")) hasTypeCheck = true;
                if (!EQUALS_ALLOWED_METHODS.contains(name)) {
                    disallowed = true;
                    return null;
                }
            }
            return super.visitMethodInvocation(n, p);
        }
    }

    private final class HashCodeBodyScanner extends BoilerplateBodyScanner {
        HashCodeBodyScanner(TypeElement owner) {
            super(owner, true, true);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee
                    && !HASHCODE_ALLOWED_METHODS.contains(ee.getSimpleName().toString())) {
                disallowed = true;
                return null;
            }
            return super.visitMethodInvocation(n, p);
        }
    }

    private final class ToStringBodyScanner extends BoilerplateBodyScanner {
        private final String simpleName;
        private final Set<String> expectedFields;
        final Set<String> labeledFields = new HashSet<>();
        boolean hasClassName;

        ToStringBodyScanner(TypeElement owner, String simpleName, Set<String> expectedFields) {
            super(owner, false, false);
            this.simpleName = simpleName;
            this.expectedFields = expectedFields;
        }

        @Override
        public Void visitLiteral(LiteralTree n, Void p) {
            if (n.getValue() instanceof String s) {
                if (s.contains(simpleName)) hasClassName = true;
                for (var field : expectedFields) {
                    if (containsFieldLabel(s, field)) labeledFields.add(field);
                }
            }
            return super.visitLiteral(n, p);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                var name = ee.getSimpleName().toString();
                var calleeOwner = ee.getEnclosingElement() instanceof TypeElement te
                        ? te.getQualifiedName().toString() : "";
                if (name.equals("getSimpleName")) {
                    hasClassName = true;
                } else if (!name.equals("toString") && !name.equals("getClass")
                        && !TOSTRING_ALLOWED_OWNERS.contains(calleeOwner)) {
                    disallowed = true;
                    return null;
                }
            }
            return super.visitMethodInvocation(n, p);
        }
    }
}

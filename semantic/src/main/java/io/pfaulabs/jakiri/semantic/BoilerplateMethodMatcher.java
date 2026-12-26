package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BindingPatternTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.InstanceOfTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.BuilderCandidateFact;
import io.pfaulabs.jakiri.semantic.Facts.FieldStructureFact;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Locale;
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
import org.jspecify.annotations.Nullable;

/// Matches hand-written boilerplate `equals`/`hashCode`/`toString` methods and
/// nested `static` `*Builder` classes for [ClassBoilerplateAnalyzer].
@RequiredArgsConstructor
final class BoilerplateMethodMatcher {
    private static final Set<String> EQUALS_ALLOWED_METHODS = Set.of("equals", "deepEquals", "compare", "getClass");
    private static final Set<String> HASHCODE_ALLOWED_METHODS =
            Set.of("hash", "hashCode", "deepHashCode", "doubleToLongBits", "floatToIntBits");
    private static final Set<String> TOSTRING_ALLOWED_OWNERS = Set.of(
            "java.lang.String",
            "java.lang.StringBuilder",
            "java.lang.StringBuffer",
            "java.util.StringJoiner",
            "java.util.Arrays",
            "java.util.Objects",
            "java.lang.Object");

    private final Trees trees;
    private final SymbolKeys symbols;

    boolean isHandWrittenField(VariableTree vt, VariableElement ve, List<AnnotationFact> annos, SourceLocator locator) {
        return symbols.isExplicit(ve)
                && !SymbolKeys.hasAnnotation(annos, "lombok.Generated")
                && locator.hasFieldDeclaration(
                        locator.startOffset(vt),
                        locator.endOffset(vt),
                        ve.getSimpleName().toString());
    }

    boolean isHandWrittenMethodOrCtor(
            MethodTree mt,
            ExecutableElement ee,
            List<AnnotationFact> annos,
            String displayName,
            SourceLocator locator) {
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

    boolean isBoilerplateEquals(MethodTree mt, TreePath methodPath, TypeElement owner, Set<String> expectedFields) {
        if (expectedFields.isEmpty()) return false;
        var scanner = new EqualsBodyScanner(owner, owner.getQualifiedName().toString());
        AstTrees.scan(scanner, new TreePath(methodPath, mt.getBody()));
        return !scanner.disallowed && scanner.hasTypeCheck && scanner.referencedFields.containsAll(expectedFields);
    }

    boolean isBoilerplateHashCode(MethodTree mt, TreePath methodPath, TypeElement owner, Set<String> expectedFields) {
        if (expectedFields.isEmpty()) return false;
        var scanner = new HashCodeBodyScanner(owner);
        AstTrees.scan(scanner, new TreePath(methodPath, mt.getBody()));
        return !scanner.disallowed && scanner.referencedFields.containsAll(expectedFields);
    }

    boolean isBoilerplateToString(MethodTree mt, TreePath methodPath, TypeElement owner, Set<String> expectedFields) {
        if (expectedFields.isEmpty()) return false;
        var scanner = new ToStringBodyScanner(owner, owner.getSimpleName().toString(), expectedFields);
        AstTrees.scan(scanner, new TreePath(methodPath, mt.getBody()));
        return !scanner.disallowed
                && scanner.hasClassName
                // One that leaves out a field, or part of it, may do so on purpose, since `@ToString` would print it.
                && scanner.printedFields.containsAll(expectedFields)
                && scanner.labeledFields.containsAll(scanner.referencedFields);
    }

    @Nullable BuilderCandidateFact detectBuilderCandidate(
            ClassTree nestedCt,
            TreePath nestedPath,
            TypeElement nestedTe,
            TypeElement enclosingTe,
            List<FieldStructureFact> enclosingFields,
            SourceLocator locator) {
        if (!isExplicitStaticBuilderClass(nestedCt, nestedPath, nestedTe, locator) || enclosingFields.size() < 2) {
            return null;
        }
        var fieldMatch = collectBuilderFields(nestedCt, nestedPath, enclosingFields, locator);
        if (fieldMatch.matchingCount() < 2) return null;

        var methodMatch = scanBuilderMethods(nestedCt, nestedPath, nestedTe, enclosingTe, fieldMatch.fields(), locator);
        if (methodMatch.setterCount() < 2 || !methodMatch.hasBuild()) return null;

        var builderName = nestedTe.getSimpleName().toString();
        return new BuilderCandidateFact(
                nestedTe.getQualifiedName().toString(),
                builderName,
                locator.namePos(nestedCt, builderName),
                fieldMatch.matchingCount(),
                methodMatch.setterCount());
    }

    private boolean isExplicitStaticBuilderClass(
            ClassTree nestedCt, TreePath nestedPath, TypeElement nestedTe, SourceLocator locator) {
        if (nestedTe.getKind() != ElementKind.CLASS
                || nestedTe.getModifiers().contains(Modifier.ABSTRACT)
                || !nestedTe.getModifiers().contains(Modifier.STATIC)) {
            return false;
        }
        var builderName = nestedTe.getSimpleName().toString();
        if (!builderName.endsWith("Builder")) return false;
        var annos = symbols.extractAnnotations(nestedCt.getModifiers(), nestedTe, nestedPath);
        return symbols.isExplicit(nestedTe)
                && !SymbolKeys.hasAnnotation(annos, "lombok.Generated")
                && locator.hasClassHeader(locator.startOffset(nestedCt), locator.endOffset(nestedCt), builderName);
    }

    private BuilderFields collectBuilderFields(
            ClassTree nestedCt, TreePath nestedPath, List<FieldStructureFact> enclosingFields, SourceLocator locator) {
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
                    || !isHandWrittenField(vt, ve, symbols.extractAnnotations(vt.getModifiers(), ve, mp), locator)) {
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
            ClassTree nestedCt,
            TreePath nestedPath,
            TypeElement nestedTe,
            TypeElement enclosingTe,
            Map<String, VariableElement> builderFields,
            SourceLocator locator) {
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
            if (!isHandWrittenMethodOrCtor(
                    mt, ee, symbols.extractAnnotations(mt.getModifiers(), ee, mp), name, locator)) {
                continue;
            }
            if (name.equals("build")
                    && ee.getParameters().isEmpty()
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

    @Nullable VariableElement resolveOwnInstanceField(ExpressionTree expr, TreePath parentPath, TypeElement owner) {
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

    boolean resolvesToElement(TreePath exprPath, Element expected) {
        return expected.equals(trees.getElement(AstTrees.unwrapParensPath(exprPath)));
    }

    private @Nullable VariableElement ownInstanceFieldAt(TreePath path, TypeElement owner) {
        if (trees.getElement(path) instanceof VariableElement ve
                && ve.getKind() == ElementKind.FIELD
                && !ve.getModifiers().contains(Modifier.STATIC)
                && owner.equals(ve.getEnclosingElement())) {
            return ve;
        }
        return null;
    }

    private boolean isBuilderSetter(
            MethodTree mt,
            TreePath methodPath,
            ExecutableElement ee,
            TypeElement builderTe,
            Map<String, VariableElement> builderFields) {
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
                && resolvesToElement(
                        new TreePath(atPath, at.getExpression()),
                        ee.getParameters().get(0));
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

    private record BuilderFields(Map<String, VariableElement> fields, int matchingCount) {}

    private record BuilderMethods(int setterCount, boolean hasBuild) {}

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private class BoilerplateBodyScanner extends TreePathScanner<Void, Void> {
        private final TypeElement owner;
        private final boolean forbidAllocAndWrite;
        final Set<String> referencedFields = new HashSet<>();
        boolean disallowed;

        @Override
        public Void scan(@Nullable Tree tree, Void p) {
            if (disallowed || tree == null) return null;
            var bad = switch (tree) {
                case ForLoopTree ignored -> true;
                case EnhancedForLoopTree ignored -> true;
                case WhileLoopTree ignored -> true;
                case DoWhileLoopTree ignored -> true;
                case TryTree ignored -> true;
                case ThrowTree ignored -> true;
                case LambdaExpressionTree ignored -> true;
                case NewClassTree ignored -> forbidAllocAndWrite;
                default -> false;
            };
            if (bad) {
                disallowed = true;
                return null;
            }
            return super.scan(tree, p);
        }

        @Override
        public Void visitAssignment(AssignmentTree n, Void p) {
            if (forbidAllocAndWrite && resolveOwnInstanceField(n.getVariable(), getCurrentPath(), owner) != null) {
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
            if (ve != null) onField(ve.getSimpleName().toString(), path);
        }

        void onField(String name, TreePath path) {
            referencedFields.add(name);
        }
    }

    private final class EqualsBodyScanner extends BoilerplateBodyScanner {
        private final String ownerFq;
        boolean hasTypeCheck;

        EqualsBodyScanner(TypeElement owner, String ownerFq) {
            super(owner, true);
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
            super(owner, true);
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
        final Set<String> printedFields = new HashSet<>();
        boolean hasClassName;

        ToStringBodyScanner(TypeElement owner, String simpleName, Set<String> expectedFields) {
            super(owner, false);
            this.simpleName = simpleName;
            this.expectedFields = expectedFields;
        }

        @Override
        void onField(String name, TreePath path) {
            super.onField(name, path);
            if (isPrinted(path)) printedFields.add(name);
        }

        /// Whether the text has all of the value, unlike `token != null` or `token.substring(0, 2)`.
        private static boolean isPrinted(TreePath path) {
            var value = path.getLeaf();
            return switch (path.getParentPath().getLeaf()) {
                case ParenthesizedTree ignored -> isPrinted(path.getParentPath());
                case ConditionalExpressionTree choice ->
                    !choice.getCondition().equals(value) && isPrinted(path.getParentPath());
                case BinaryTree sum -> sum.getKind() == Tree.Kind.PLUS;
                case CompoundAssignmentTree ignored -> true;
                case ReturnTree ignored -> true;
                case MethodInvocationTree call ->
                    call.getArguments().contains(value)
                            && !AstTrees.simpleCallName(call)
                                    .toLowerCase(Locale.ROOT)
                                    .contains("hashcode");
                case MemberSelectTree select -> select.getIdentifier().contentEquals("toString");
                default -> false;
            };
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
                if (name.equals("getSimpleName")) {
                    hasClassName = true;
                } else if (!name.equals("toString")
                        && !name.equals("getClass")
                        && !TOSTRING_ALLOWED_OWNERS.contains(SymbolKeys.enclosingTypeFq(ee))) {
                    disallowed = true;
                    return null;
                }
            }
            return super.visitMethodInvocation(n, p);
        }
    }
}

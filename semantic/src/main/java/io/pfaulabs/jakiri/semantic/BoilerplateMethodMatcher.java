package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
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
        var ownerFq = owner.getQualifiedName().toString();
        var state = new boolean[]{false, false}; // [hasTypeCheck, disallowed]
        var referencedFields = new HashSet<String>();

        new TreePathScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (state[1]) return null;
                if (isDisallowedBoilerplateTree(tree, true)) {
                    state[1] = true;
                    return null;
                }
                return super.scan(tree, p);
            }

            @Override
            public Void visitAssignment(AssignmentTree n, Void p) {
                if (resolveOwnInstanceField(n.getVariable(), getCurrentPath(), owner) != null) {
                    state[1] = true;
                    return null;
                }
                return super.visitAssignment(n, p);
            }

            @Override
            public Void visitInstanceOf(InstanceOfTree n, Void p) {
                var typeTree = n.getType();
                if (typeTree != null) {
                    var tm = trees.getTypeMirror(new TreePath(getCurrentPath(), typeTree));
                    if (tm != null && symbols.erasedTypeName(tm).equals(ownerFq)) state[0] = true;
                } else if (n.getPattern() instanceof BindingPatternTree bp) {
                    var tm = trees.getTypeMirror(new TreePath(getCurrentPath(), bp.getVariable()));
                    if (tm != null && symbols.erasedTypeName(tm).equals(ownerFq)) state[0] = true;
                }
                return super.visitInstanceOf(n, p);
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
                if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                    var name = ee.getSimpleName().toString();
                    if (name.equals("getClass")) state[0] = true;
                    if (!EQUALS_ALLOWED_METHODS.contains(name)) {
                        state[1] = true;
                        return null;
                    }
                }
                return super.visitMethodInvocation(n, p);
            }

            @Override
            public Void visitIdentifier(IdentifierTree n, Void p) {
                recordOwnFieldRead(getCurrentPath(), owner, referencedFields);
                return super.visitIdentifier(n, p);
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree n, Void p) {
                recordOwnFieldRead(getCurrentPath(), owner, referencedFields);
                return super.visitMemberSelect(n, p);
            }
        }.scan(new TreePath(methodPath, mt.getBody()), null);

        return !state[1] && state[0] && referencedFields.containsAll(expectedFields);
    }

    boolean isBoilerplateHashCode(
            MethodTree mt, TreePath methodPath, TypeElement owner, List<FieldStructureFact> instanceFields
    ) {
        var expectedFields = nonTransientFieldNames(instanceFields);
        if (expectedFields.isEmpty()) return false;
        var disallowed = new boolean[]{false};
        var referencedFields = new HashSet<String>();

        new TreePathScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (disallowed[0]) return null;
                if (isDisallowedBoilerplateTree(tree, true)) {
                    disallowed[0] = true;
                    return null;
                }
                return super.scan(tree, p);
            }

            @Override
            public Void visitAssignment(AssignmentTree n, Void p) {
                if (resolveOwnInstanceField(n.getVariable(), getCurrentPath(), owner) != null) {
                    disallowed[0] = true;
                    return null;
                }
                return super.visitAssignment(n, p);
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
                if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee
                        && !HASHCODE_ALLOWED_METHODS.contains(ee.getSimpleName().toString())) {
                    disallowed[0] = true;
                    return null;
                }
                return super.visitMethodInvocation(n, p);
            }

            @Override
            public Void visitIdentifier(IdentifierTree n, Void p) {
                recordOwnFieldRead(getCurrentPath(), owner, referencedFields);
                return super.visitIdentifier(n, p);
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree n, Void p) {
                recordOwnFieldRead(getCurrentPath(), owner, referencedFields);
                return super.visitMemberSelect(n, p);
            }
        }.scan(new TreePath(methodPath, mt.getBody()), null);

        return !disallowed[0] && referencedFields.containsAll(expectedFields);
    }

    boolean isBoilerplateToString(
            MethodTree mt, TreePath methodPath, TypeElement owner, List<FieldStructureFact> instanceFields
    ) {
        var expectedFields = nonTransientFieldNames(instanceFields);
        if (expectedFields.isEmpty()) return false;
        var simpleName = owner.getSimpleName().toString();
        var flags = new boolean[]{false, false, false}; // [hasClassName, hasEqualsSep, disallowed]
        var referencedFields = new HashSet<String>();

        new TreePathScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                if (flags[2]) return null;
                if (isDisallowedBoilerplateTree(tree, false)) {
                    flags[2] = true;
                    return null;
                }
                return super.scan(tree, p);
            }

            @Override
            public Void visitLiteral(LiteralTree n, Void p) {
                if (n.getValue() instanceof String s) {
                    if (s.contains(simpleName)) flags[0] = true;
                    if (s.contains("=")) flags[1] = true;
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
                        flags[0] = true;
                    } else if (!name.equals("toString") && !name.equals("getClass")
                            && !TOSTRING_ALLOWED_OWNERS.contains(calleeOwner)) {
                        flags[2] = true;
                        return null;
                    }
                }
                return super.visitMethodInvocation(n, p);
            }

            @Override
            public Void visitIdentifier(IdentifierTree n, Void p) {
                recordOwnFieldRead(getCurrentPath(), owner, referencedFields);
                return super.visitIdentifier(n, p);
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree n, Void p) {
                recordOwnFieldRead(getCurrentPath(), owner, referencedFields);
                return super.visitMemberSelect(n, p);
            }
        }.scan(new TreePath(methodPath, mt.getBody()), null);

        return !flags[2] && flags[0] && flags[1] && !referencedFields.isEmpty()
                && referencedFields.size() >= (expectedFields.size() + 1) / 2;
    }

    BuilderCandidateFact detectBuilderCandidate(
            ClassTree nestedCt,
            TreePath nestedPath,
            TypeElement nestedTe,
            TypeElement enclosingTe,
            List<FieldStructureFact> enclosingFields,
            SourceLocator locator
    ) {
        if (nestedTe.getKind() != ElementKind.CLASS
                || nestedTe.getModifiers().contains(Modifier.ABSTRACT)
                || !nestedTe.getModifiers().contains(Modifier.STATIC)) {
            return null;
        }
        var builderName = nestedTe.getSimpleName().toString();
        if (!builderName.endsWith("Builder")) return null;
        var annos = symbols.extractAnnotations(nestedCt.getModifiers(), nestedTe);
        if (!symbols.isExplicit(nestedTe) || SymbolKeys.hasAnnotation(annos, "lombok.Generated")
                || !locator.hasClassHeader(locator.startOffset(nestedCt), locator.endOffset(nestedCt), builderName)) {
            return null;
        }

        var enclosingFieldTypes = new HashMap<String, String>();
        for (var f : enclosingFields) enclosingFieldTypes.put(f.name(), f.typeFq());
        if (enclosingFieldTypes.size() < 2) return null;

        var builderFields = new HashMap<String, VariableElement>();
        var matchingFieldCount = 0;
        for (var m : nestedCt.getMembers()) {
            if (!(m instanceof VariableTree vt)) continue;
            var mp = new TreePath(nestedPath, vt);
            if (!(trees.getElement(mp) instanceof VariableElement ve)
                    || ve.getKind() != ElementKind.FIELD
                    || ve.getModifiers().contains(Modifier.STATIC)) {
                continue;
            }
            var fAnnos = symbols.extractAnnotations(vt.getModifiers(), ve);
            var name = ve.getSimpleName().toString();
            if (!symbols.isExplicit(ve) || SymbolKeys.hasAnnotation(fAnnos, "lombok.Generated")
                    || !locator.hasFieldDeclaration(locator.startOffset(vt), locator.endOffset(vt), name)) {
                continue;
            }
            builderFields.put(name, ve);
            var enclosingType = enclosingFieldTypes.get(name);
            if (enclosingType != null && enclosingType.equals(symbols.erasedTypeName(ve.asType()))) {
                matchingFieldCount++;
            }
        }
        if (matchingFieldCount < 2) return null;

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
            var mName = ee.getSimpleName().toString();
            var mAnnos = symbols.extractAnnotations(mt.getModifiers(), ee);
            if (!symbols.isExplicit(ee) || SymbolKeys.hasAnnotation(mAnnos, "lombok.Generated")
                    || !locator.hasMethodOrCtorHeader(locator.startOffset(mt), locator.endOffset(mt), mName)) {
                continue;
            }
            if (mName.equals("build") && ee.getParameters().isEmpty()
                    && symbols.erasedTypeName(ee.getReturnType()).equals(enclosingFq)) {
                hasBuild = true;
            } else if (ee.getParameters().size() == 1
                    && symbols.erasedTypeName(ee.getReturnType()).equals(builderFq)
                    && isBuilderSetter(mt, mp, ee, nestedTe, builderFields)) {
                setterCount++;
            }
        }

        if (setterCount < 2 || !hasBuild) return null;
        return new BuilderCandidateFact(
                symbols.symbolKey(nestedTe), builderName, locator.namePos(nestedCt, builderName),
                matchingFieldCount, setterCount, true
        );
    }

    VariableElement resolveOwnInstanceField(ExpressionTree expr, TreePath parentPath, TypeElement owner) {
        if (expr instanceof IdentifierTree id) {
            if (trees.getElement(new TreePath(parentPath, id)) instanceof VariableElement ve
                    && ve.getKind() == ElementKind.FIELD
                    && !ve.getModifiers().contains(Modifier.STATIC)
                    && owner.equals(ve.getEnclosingElement())) {
                return ve;
            }
            return null;
        }
        if (expr instanceof MemberSelectTree ms
                && ms.getExpression() instanceof IdentifierTree recv
                && recv.getName().contentEquals("this")
                && trees.getElement(new TreePath(parentPath, ms)) instanceof VariableElement ve
                && ve.getKind() == ElementKind.FIELD
                && !ve.getModifiers().contains(Modifier.STATIC)
                && owner.equals(ve.getEnclosingElement())) {
            return ve;
        }
        return null;
    }

    boolean resolvesToElement(ExpressionTree expr, TreePath exprPath, Element expected) {
        if (expr instanceof ParenthesizedTree pt) {
            return resolvesToElement(pt.getExpression(), new TreePath(exprPath, pt.getExpression()), expected);
        }
        return expected.equals(trees.getElement(exprPath));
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
        if (fieldEl == null || !builderFields.containsKey(fieldEl.getSimpleName().toString())) {
            return false;
        }
        return resolvesToElement(at.getExpression(), new TreePath(atPath, at.getExpression()), ee.getParameters().get(0));
    }

    private void recordOwnFieldRead(TreePath path, TypeElement owner, Set<String> out) {
        if (trees.getElement(path) instanceof VariableElement ve
                && ve.getKind() == ElementKind.FIELD
                && !ve.getModifiers().contains(Modifier.STATIC)
                && owner.equals(ve.getEnclosingElement())) {
            out.add(ve.getSimpleName().toString());
        }
    }

    private static boolean isDisallowedBoilerplateTree(Tree tree, boolean forbidNewClass) {
        return tree instanceof ForLoopTree
                || tree instanceof EnhancedForLoopTree
                || tree instanceof WhileLoopTree
                || tree instanceof DoWhileLoopTree
                || tree instanceof TryTree
                || tree instanceof ThrowTree
                || tree instanceof LambdaExpressionTree
                || (forbidNewClass && tree instanceof NewClassTree);
    }

    private static Set<String> nonTransientFieldNames(List<FieldStructureFact> fields) {
        var names = new HashSet<String>();
        for (var f : fields) {
            if (!f.isTransient()) names.add(f.name());
        }
        return names;
    }
}

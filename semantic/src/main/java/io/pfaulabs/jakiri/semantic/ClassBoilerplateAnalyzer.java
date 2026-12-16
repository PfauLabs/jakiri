package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.*;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.util.Types;

/**
 * Extracts pointer-free structural facts about concrete classes (fields, constructors, trivial
 * accessors, loggers, boilerplate Object methods, and hand-written Builder classes) while strictly
 * filtering out javac-synthesized and Lombok-generated AST nodes even without {@code lombok.config}.
 */
final class ClassBoilerplateAnalyzer {
    private static final Set<String> NON_NULL_SIMPLE_NAMES = Set.of("NonNull", "NotNull", "Nonnull");
    private static final Set<String> SERIALIZATION_METHODS = Set.of(
            "readObject", "writeObject", "readResolve", "writeReplace", "readObjectNoData"
    );
    private static final Set<String> DEFENSIVE_COPY_METHODS = Set.of(
            "requireNonNull", "copyOf", "unmodifiableList", "unmodifiableSet",
            "unmodifiableMap", "unmodifiableCollection", "unmodifiableSortedSet",
            "unmodifiableSortedMap", "unmodifiableNavigableSet", "unmodifiableNavigableMap",
            "clone"
    );
    private static final Set<String> VALIDATION_OWNERS = Set.of(
            "java.util.Objects",
            "com.google.common.base.Preconditions",
            "org.springframework.util.Assert",
            "org.apache.commons.lang3.Validate"
    );

    private final Trees trees;
    private final Types types;
    private final SymbolKeys symbols;
    private final BoilerplateMethodMatcher methodMatcher;

    ClassBoilerplateAnalyzer(Trees trees, Types types, SymbolKeys symbols) {
        this.trees = trees;
        this.types = types;
        this.symbols = symbols;
        this.methodMatcher = new BoilerplateMethodMatcher(trees, symbols);
    }

    ClassStructureFact analyzeClass(
            ClassTree node,
            TreePath classPath,
            TypeElement te,
            String classKey,
            List<AnnotationFact> classAnnos,
            SourceLocator locator
    ) {
        var extendsObject = isExtendsObject(te);
        var isMember = te.getNestingKind() == NestingKind.MEMBER;
        var isStaticNested = isMember && te.getModifiers().contains(Modifier.STATIC);
        var isInnerNonStatic = isMember && !isStaticNested;
        var isFinal = te.getModifiers().contains(Modifier.FINAL);
        var isSealed = te.getModifiers().contains(Modifier.SEALED);

        var lombokAnnos = new TreeSet<String>();
        var allClassAnnos = new TreeSet<String>();
        for (var a : classAnnos) {
            allClassAnnos.add(a.fqName());
            if (a.fqName().startsWith("lombok.")) lombokAnnos.add(a.simpleName());
        }

        var hasCustomSerialization = implementsExternalizable(te);
        var hasSynchronized = false;
        var hasInstanceInitBlock = false;
        var hasNative = false;
        var hasMain = false;

        var instanceFields = new ArrayList<FieldStructureFact>();
        var instanceFieldEls = new HashMap<String, VariableElement>();
        var loggerFields = new ArrayList<LoggerFieldFact>();
        var staticFieldCount = 0;

        // Pass 1: hand-written fields and initializer blocks
        for (var member : node.getMembers()) {
            if (member instanceof BlockTree bt) {
                if (!bt.isStatic()) hasInstanceInitBlock = true;
                if (containsSynchronizedBlock(bt)) hasSynchronized = true;
                continue;
            }
            if (!(member instanceof VariableTree vt)) continue;
            var memberPath = new TreePath(classPath, vt);
            if (!(trees.getElement(memberPath) instanceof VariableElement ve) || ve.getKind() != ElementKind.FIELD) {
                continue;
            }
            var annos = symbols.extractAnnotations(vt.getModifiers(), ve);
            if (!isHandWrittenField(vt, ve, annos, locator)) continue;

            if (ve.getModifiers().contains(Modifier.STATIC)) {
                staticFieldCount++;
                if (ve.getModifiers().contains(Modifier.PRIVATE) && ve.getModifiers().contains(Modifier.FINAL)) {
                    var lk = detectLoggerKind(vt, memberPath, ve, te);
                    if (lk != null) {
                        var fieldName = ve.getSimpleName().toString();
                        loggerFields.add(new LoggerFieldFact(
                                fieldName, symbols.symbolKey(ve), lk, locator.namePos(vt, fieldName)
                        ));
                    }
                }
            } else {
                var fieldName = ve.getSimpleName().toString();
                var fieldLombok = new TreeSet<String>();
                var fieldOther = new TreeSet<String>();
                var nonNull = false;
                for (var a : annos) {
                    if (NON_NULL_SIMPLE_NAMES.contains(a.simpleName())) nonNull = true;
                    if (a.fqName().startsWith("lombok.")) fieldLombok.add(a.simpleName());
                    else fieldOther.add(a.fqName());
                }
                instanceFields.add(new FieldStructureFact(
                        fieldName,
                        symbols.symbolKey(ve),
                        symbols.erasedTypeName(ve.asType()),
                        SymbolKeys.visibilityOf(ve.getModifiers()),
                        ve.getModifiers().contains(Modifier.FINAL),
                        ve.getModifiers().contains(Modifier.VOLATILE),
                        ve.getModifiers().contains(Modifier.TRANSIENT),
                        vt.getInitializer() != null,
                        nonNull,
                        fieldLombok,
                        fieldOther,
                        locator.namePos(vt, fieldName)
                ));
                instanceFieldEls.put(fieldName, ve);
            }
        }

        var requiredFieldNames = new ArrayList<String>();
        var allLombokFieldNames = new ArrayList<String>();
        for (var f : instanceFields) {
            if (!f.hasInitializer() && (f.isFinal() || f.isNonNullAnnotated())) requiredFieldNames.add(f.name());
            if (!(f.isFinal() && f.hasInitializer())) allLombokFieldNames.add(f.name());
        }

        var constructors = new ArrayList<CtorStructureFact>();
        var accessors = new ArrayList<AccessorFact>();
        var builderCandidates = new ArrayList<BuilderCandidateFact>();
        var staticMethodCount = 0;
        var instanceMethodCount = 0;
        var hasBoilerplateEquals = false;
        Pos equalsPos = null;
        var hasBoilerplateHashCode = false;
        Pos hashCodePos = null;
        var hasBoilerplateToString = false;
        Pos toStringPos = null;

        // Pass 2: hand-written constructors, methods, and nested Builder classes
        for (var member : node.getMembers()) {
            if (member instanceof MethodTree mt) {
                var memberPath = new TreePath(classPath, mt);
                if (!(trees.getElement(memberPath) instanceof ExecutableElement ee)) continue;
                var annos = symbols.extractAnnotations(mt.getModifiers(), ee);
                var isCtor = ee.getKind() == ElementKind.CONSTRUCTOR;
                var displayName = isCtor ? te.getSimpleName().toString() : ee.getSimpleName().toString();
                if (!isHandWrittenMethodOrCtor(mt, ee, annos, displayName, locator)) continue;

                if (ee.getModifiers().contains(Modifier.SYNCHRONIZED) || containsSynchronizedBlock(mt.getBody())) {
                    hasSynchronized = true;
                }
                if (ee.getModifiers().contains(Modifier.NATIVE)) hasNative = true;

                if (isCtor) {
                    constructors.add(analyzeConstructor(
                            mt, memberPath, ee, te, annos, instanceFields, requiredFieldNames, allLombokFieldNames, locator
                    ));
                } else if (ee.getModifiers().contains(Modifier.STATIC)) {
                    staticMethodCount++;
                    if (isMainMethod(ee)) hasMain = true;
                } else {
                    instanceMethodCount++;
                    if (SERIALIZATION_METHODS.contains(displayName)) hasCustomSerialization = true;
                    var acc = detectAccessor(mt, memberPath, ee, te, annos, instanceFieldEls, locator);
                    if (acc != null) {
                        accessors.add(acc);
                    } else if (!instanceFields.isEmpty() && mt.getBody() != null) {
                        if (methodMatcher.isEqualsSignature(ee)
                                && methodMatcher.isBoilerplateEquals(mt, memberPath, te, instanceFields)) {
                            hasBoilerplateEquals = true;
                            equalsPos = locator.namePos(mt, "equals");
                        } else if (BoilerplateMethodMatcher.isHashCodeSignature(ee)
                                && methodMatcher.isBoilerplateHashCode(mt, memberPath, te, instanceFields)) {
                            hasBoilerplateHashCode = true;
                            hashCodePos = locator.namePos(mt, "hashCode");
                        } else if (methodMatcher.isToStringSignature(ee)
                                && methodMatcher.isBoilerplateToString(mt, memberPath, te, instanceFields)) {
                            hasBoilerplateToString = true;
                            toStringPos = locator.namePos(mt, "toString");
                        }
                    }
                }
            } else if (member instanceof ClassTree nestedCt) {
                var nestedPath = new TreePath(classPath, nestedCt);
                if (trees.getElement(nestedPath) instanceof TypeElement nestedTe) {
                    var bc = methodMatcher.detectBuilderCandidate(nestedCt, nestedPath, nestedTe, te, instanceFields, locator);
                    if (bc != null) builderCandidates.add(bc);
                }
            }
        }

        return new ClassStructureFact(
                classKey, extendsObject, isStaticNested, isInnerNonStatic, isFinal, isSealed,
                hasSynchronized, hasCustomSerialization, hasInstanceInitBlock, hasNative, hasMain,
                lombokAnnos, allClassAnnos, instanceFields, staticFieldCount, staticMethodCount, instanceMethodCount,
                loggerFields, constructors, accessors,
                hasBoilerplateEquals, equalsPos, hasBoilerplateHashCode, hashCodePos,
                hasBoilerplateToString, toStringPos, builderCandidates
        );
    }

    private boolean isHandWrittenField(VariableTree vt, VariableElement ve, List<AnnotationFact> annos, SourceLocator locator) {
        return symbols.isExplicit(ve)
                && !SymbolKeys.hasAnnotation(annos, "lombok.Generated")
                && locator.hasFieldDeclaration(locator.startOffset(vt), locator.endOffset(vt), ve.getSimpleName().toString());
    }

    private boolean isHandWrittenMethodOrCtor(
            MethodTree mt, ExecutableElement ee, List<AnnotationFact> annos, String displayName, SourceLocator locator
    ) {
        return symbols.isExplicit(ee)
                && !SymbolKeys.hasAnnotation(annos, "lombok.Generated")
                && locator.hasMethodOrCtorHeader(locator.startOffset(mt), locator.endOffset(mt), displayName);
    }

    private LoggerKind detectLoggerKind(VariableTree vt, TreePath varPath, VariableElement ve, TypeElement enclosing) {
        if (!(vt.getInitializer() instanceof MethodInvocationTree call)) return null;
        var callPath = new TreePath(varPath, call);
        if (!(trees.getElement(callPath) instanceof ExecutableElement callee)
                || !(callee.getEnclosingElement() instanceof TypeElement calleeOwner)) {
            return null;
        }
        var fieldType = symbols.erasedTypeName(ve.asType());
        var ownerFq = calleeOwner.getQualifiedName().toString();
        var methodName = callee.getSimpleName().toString();
        var enclosingFq = enclosing.getQualifiedName().toString();
        var args = call.getArguments();

        if (fieldType.equals("org.slf4j.Logger") && ownerFq.equals("org.slf4j.LoggerFactory")
                && methodName.equals("getLogger") && args.size() == 1 && isClassLiteralOf(args.get(0), callPath, enclosingFq)) {
            return LoggerKind.SLF4J;
        }
        if (fieldType.equals("org.apache.logging.log4j.Logger") && ownerFq.equals("org.apache.logging.log4j.LogManager")
                && methodName.equals("getLogger")
                && (args.isEmpty() || (args.size() == 1 && isClassLiteralOf(args.get(0), callPath, enclosingFq)))) {
            return LoggerKind.LOG4J2;
        }
        if (fieldType.equals("java.util.logging.Logger") && ownerFq.equals("java.util.logging.Logger")
                && methodName.equals("getLogger") && args.size() == 1 && isClassGetNameOf(args.get(0), callPath, enclosingFq)) {
            return LoggerKind.JUL;
        }
        if (fieldType.equals("org.apache.commons.logging.Log") && ownerFq.equals("org.apache.commons.logging.LogFactory")
                && methodName.equals("getLog") && args.size() == 1 && isClassLiteralOf(args.get(0), callPath, enclosingFq)) {
            return LoggerKind.COMMONS_LOG;
        }
        if (fieldType.equals("org.jboss.logging.Logger") && ownerFq.equals("org.jboss.logging.Logger")
                && methodName.equals("getLogger") && args.size() == 1 && isClassLiteralOf(args.get(0), callPath, enclosingFq)) {
            return LoggerKind.JBOSS_LOG;
        }
        return null;
    }

    private boolean isClassLiteralOf(ExpressionTree expr, TreePath parentPath, String targetFq) {
        if (!(expr instanceof MemberSelectTree ms) || !ms.getIdentifier().contentEquals("class")) return false;
        var tm = trees.getTypeMirror(new TreePath(new TreePath(parentPath, ms), ms.getExpression()));
        return tm != null && symbols.erasedTypeName(tm).equals(targetFq);
    }

    private boolean isClassGetNameOf(ExpressionTree expr, TreePath parentPath, String targetFq) {
        if (!(expr instanceof MethodInvocationTree mi) || !mi.getArguments().isEmpty()
                || !(mi.getMethodSelect() instanceof MemberSelectTree ms)
                || !ms.getIdentifier().contentEquals("getName")) {
            return false;
        }
        return isClassLiteralOf(ms.getExpression(), new TreePath(new TreePath(parentPath, mi), ms), targetFq);
    }

    private CtorStructureFact analyzeConstructor(
            MethodTree mt, TreePath ctorPath, ExecutableElement ee, TypeElement owner,
            List<AnnotationFact> annos, List<FieldStructureFact> instanceFields,
            List<String> requiredFieldNames, List<String> allLombokFieldNames, SourceLocator locator
    ) {
        var paramEls = ee.getParameters();
        var paramCount = paramEls.size();
        var hasAnnotations = !annos.isEmpty();
        var hasAnnotatedParams = mt.getParameters().stream()
                .anyMatch(pt -> pt.getModifiers() != null && !pt.getModifiers().getAnnotations().isEmpty());

        var paramIndexByEl = new HashMap<Element, Integer>();
        for (var i = 0; i < paramEls.size(); i++) paramIndexByEl.put(paramEls.get(i), i);

        var stmts = mt.getBody() != null ? mt.getBody().getStatements() : List.<StatementTree>of();
        var callsSuperWithArgs = false;
        var callsThis = false;
        var startIdx = 0;
        if (!stmts.isEmpty() && stmts.get(0) instanceof ExpressionStatementTree est
                && est.getExpression() instanceof MethodInvocationTree mi
                && mi.getMethodSelect() instanceof IdentifierTree id) {
            var name = id.getName().toString();
            if (name.equals("super")) {
                callsSuperWithArgs = !mi.getArguments().isEmpty();
                startIdx = 1;
            } else if (name.equals("this")) {
                callsThis = true;
                startIdx = 1;
            }
        }

        var remaining = stmts.subList(startIdx, stmts.size());
        var bodyPath = mt.getBody() != null ? new TreePath(ctorPath, mt.getBody()) : ctorPath;
        var isEmptyBody = !callsSuperWithArgs && !callsThis && remaining.isEmpty();
        var isUnsupportedThrowOnly = !callsSuperWithArgs && !callsThis
                && remaining.size() == 1 && isUnsupportedThrowStmt(remaining.get(0), bodyPath);

        var pureByParam = new String[paramCount];
        var recordByParam = new String[paramCount];
        var pureAssignedFields = new HashSet<String>();
        var recordAssignedFields = new HashSet<String>();
        var pureOk = !callsSuperWithArgs && !callsThis && paramCount > 0 && remaining.size() == paramCount;
        var recordOk = !callsSuperWithArgs && !callsThis && paramCount == instanceFields.size() && paramCount > 0;

        for (var stmt : remaining) {
            var stmtPath = new TreePath(bodyPath, stmt);
            if (stmt instanceof ExpressionStatementTree est && est.getExpression() instanceof AssignmentTree at) {
                var atPath = new TreePath(stmtPath, at);
                var fieldEl = methodMatcher.resolveOwnInstanceField(at.getVariable(), atPath, owner);
                if (fieldEl == null) {
                    pureOk = false;
                    recordOk = false;
                    break;
                }
                var fieldName = fieldEl.getSimpleName().toString();
                var rhsPath = new TreePath(atPath, at.getExpression());
                var directParam = resolveDirectParam(at.getExpression(), rhsPath, paramIndexByEl);
                if (directParam != null) {
                    if (pureOk && pureByParam[directParam] == null && pureAssignedFields.add(fieldName)) {
                        pureByParam[directParam] = fieldName;
                    } else {
                        pureOk = false;
                    }
                    if (recordOk && recordByParam[directParam] == null && recordAssignedFields.add(fieldName)
                            && typesMatch(fieldEl, paramEls.get(directParam))) {
                        recordByParam[directParam] = fieldName;
                    } else {
                        recordOk = false;
                    }
                } else {
                    pureOk = false;
                    var wrappedParam = resolveValidatedOrCopiedParam(at.getExpression(), rhsPath, paramIndexByEl);
                    if (recordOk && wrappedParam != null && recordByParam[wrappedParam] == null
                            && recordAssignedFields.add(fieldName)
                            && typesMatch(fieldEl, paramEls.get(wrappedParam))) {
                        recordByParam[wrappedParam] = fieldName;
                    } else {
                        recordOk = false;
                    }
                }
            } else {
                pureOk = false;
                if (recordOk && !isRecordCompatibleGuard(stmt, stmtPath)) recordOk = false;
            }
        }

        var assignedFieldNames = new ArrayList<String>();
        if (pureOk) {
            for (var name : pureByParam) {
                if (name == null) {
                    pureOk = false;
                    assignedFieldNames.clear();
                    break;
                }
                assignedFieldNames.add(name);
            }
        }

        var recordCanonical = recordOk && recordAssignedFields.size() == instanceFields.size();
        if (recordCanonical) {
            for (var name : recordByParam) {
                if (name == null) {
                    recordCanonical = false;
                    break;
                }
            }
        }
        var recordDelegating = callsThis && remaining.isEmpty();

        return new CtorStructureFact(
                symbols.symbolKey(ee),
                SymbolKeys.visibilityOf(ee.getModifiers()),
                locator.namePos(mt, owner.getSimpleName().toString()),
                paramCount,
                hasAnnotations,
                hasAnnotatedParams,
                callsSuperWithArgs,
                callsThis,
                isEmptyBody,
                isUnsupportedThrowOnly,
                pureOk,
                assignedFieldNames,
                pureOk && !requiredFieldNames.isEmpty() && assignedFieldNames.equals(requiredFieldNames),
                pureOk && !allLombokFieldNames.isEmpty() && assignedFieldNames.equals(allLombokFieldNames),
                recordCanonical,
                recordDelegating
        );
    }

    private AccessorFact detectAccessor(
            MethodTree mt, TreePath methodPath, ExecutableElement ee, TypeElement owner,
            List<AnnotationFact> annos, Map<String, VariableElement> instanceFieldEls, SourceLocator locator
    ) {
        if (mt.getBody() == null) return null;
        var stmts = mt.getBody().getStatements();
        var bodyPath = new TreePath(methodPath, mt.getBody());
        var methodName = ee.getSimpleName().toString();
        var overridden = symbols.collectOverriddenKeys(ee);
        var isOverride = !overridden.isEmpty() || SymbolKeys.hasAnnotation(annos, "java.lang.Override");
        var hasCustomAnnos = hasNonOverrideAnnotation(annos);
        var isSync = ee.getModifiers().contains(Modifier.SYNCHRONIZED);
        var vis = SymbolKeys.visibilityOf(ee.getModifiers());

        if (ee.getParameters().isEmpty() && stmts.size() == 1
                && stmts.get(0) instanceof ReturnTree rt && rt.getExpression() != null) {
            var fieldEl = methodMatcher.resolveOwnInstanceField(rt.getExpression(), new TreePath(bodyPath, rt), owner);
            if (fieldEl == null) return null;
            var fieldName = fieldEl.getSimpleName().toString();
            if (!instanceFieldEls.containsKey(fieldName)) return null;
            var style = classifyGetterStyle(methodName, fieldName, fieldEl);
            if (style == null) return null;
            return new AccessorFact(
                    symbols.symbolKey(ee), methodName, fieldName, style, vis, isOverride, hasCustomAnnos,
                    isSync, types.isSameType(ee.getReturnType(), fieldEl.asType()), locator.namePos(mt, methodName)
            );
        }

        if (ee.getParameters().size() == 1 && (stmts.size() == 1 || stmts.size() == 2)
                && stmts.get(0) instanceof ExpressionStatementTree est
                && est.getExpression() instanceof AssignmentTree at) {
            var paramEl = ee.getParameters().get(0);
            var atPath = new TreePath(new TreePath(bodyPath, est), at);
            var fieldEl = methodMatcher.resolveOwnInstanceField(at.getVariable(), atPath, owner);
            if (fieldEl == null || fieldEl.getModifiers().contains(Modifier.FINAL)) return null;
            var fieldName = fieldEl.getSimpleName().toString();
            if (!instanceFieldEls.containsKey(fieldName)
                    || !methodMatcher.resolvesToElement(at.getExpression(), new TreePath(atPath, at.getExpression()), paramEl)) {
                return null;
            }
            AccessorStyle style = null;
            if (stmts.size() == 1 && ee.getReturnType().getKind() == TypeKind.VOID) {
                if (methodName.equals("set" + capitalize(fieldName))) style = AccessorStyle.STANDARD_SET;
            } else if (stmts.size() == 2 && stmts.get(1) instanceof ReturnTree rt
                    && rt.getExpression() instanceof IdentifierTree id && id.getName().contentEquals("this")
                    && symbols.erasedTypeName(ee.getReturnType()).equals(owner.getQualifiedName().toString())) {
                if (methodName.equals("set" + capitalize(fieldName))) style = AccessorStyle.CHAINED_SET;
                else if (methodName.equals(fieldName)) style = AccessorStyle.FLUENT_SET;
            }
            if (style == null) return null;
            return new AccessorFact(
                    symbols.symbolKey(ee), methodName, fieldName, style, vis, isOverride, hasCustomAnnos,
                    isSync, types.isSameType(paramEl.asType(), fieldEl.asType()), locator.namePos(mt, methodName)
            );
        }
        return null;
    }

    private static AccessorStyle classifyGetterStyle(String methodName, String fieldName, VariableElement fieldEl) {
        if (methodName.equals(fieldName)) return AccessorStyle.FLUENT_GET;
        var cap = capitalize(fieldName);
        if (methodName.equals("get" + cap)) return AccessorStyle.STANDARD_GET;
        if (fieldEl.asType().getKind() == TypeKind.BOOLEAN && methodName.equals("is" + cap)) {
            return AccessorStyle.STANDARD_IS;
        }
        return null;
    }

    private Integer resolveDirectParam(ExpressionTree expr, TreePath exprPath, Map<Element, Integer> paramIndexByEl) {
        if (expr instanceof ParenthesizedTree pt) {
            return resolveDirectParam(pt.getExpression(), new TreePath(exprPath, pt.getExpression()), paramIndexByEl);
        }
        if (!(expr instanceof IdentifierTree)) return null;
        var el = trees.getElement(exprPath);
        return el == null ? null : paramIndexByEl.get(el);
    }

    private Integer resolveValidatedOrCopiedParam(
            ExpressionTree expr, TreePath exprPath, Map<Element, Integer> paramIndexByEl
    ) {
        if (expr instanceof ParenthesizedTree pt) {
            return resolveValidatedOrCopiedParam(pt.getExpression(), new TreePath(exprPath, pt.getExpression()), paramIndexByEl);
        }
        var direct = resolveDirectParam(expr, exprPath, paramIndexByEl);
        if (direct != null) return direct;
        if (expr instanceof MethodInvocationTree mi && trees.getElement(exprPath) instanceof ExecutableElement callee) {
            var name = callee.getSimpleName().toString();
            if (!DEFENSIVE_COPY_METHODS.contains(name)) return null;
            if (name.equals("clone") && mi.getArguments().isEmpty()
                    && mi.getMethodSelect() instanceof MemberSelectTree ms) {
                return resolveValidatedOrCopiedParam(
                        ms.getExpression(), new TreePath(new TreePath(exprPath, ms), ms.getExpression()), paramIndexByEl
                );
            }
            if (!mi.getArguments().isEmpty()) {
                var arg0 = mi.getArguments().get(0);
                return resolveValidatedOrCopiedParam(arg0, new TreePath(exprPath, arg0), paramIndexByEl);
            }
        }
        return null;
    }

    private boolean isRecordCompatibleGuard(StatementTree stmt, TreePath stmtPath) {
        if (stmt instanceof ExpressionStatementTree est && est.getExpression() instanceof MethodInvocationTree mi) {
            if (trees.getElement(new TreePath(stmtPath, mi)) instanceof ExecutableElement callee
                    && callee.getEnclosingElement() instanceof TypeElement te) {
                return VALIDATION_OWNERS.contains(te.getQualifiedName().toString());
            }
            return false;
        }
        if (stmt instanceof IfTree it && it.getElseStatement() == null) {
            var then = it.getThenStatement();
            return then instanceof ThrowTree
                    || (then instanceof BlockTree bt && bt.getStatements().size() == 1
                    && bt.getStatements().get(0) instanceof ThrowTree);
        }
        return false;
    }

    private boolean isUnsupportedThrowStmt(StatementTree stmt, TreePath bodyPath) {
        if (!(stmt instanceof ThrowTree tt) || !(tt.getExpression() instanceof NewClassTree nc)) return false;
        var tm = trees.getTypeMirror(new TreePath(new TreePath(bodyPath, tt), nc));
        if (tm == null) return false;
        var fq = symbols.erasedTypeName(tm);
        return fq.equals("java.lang.UnsupportedOperationException") || fq.equals("java.lang.AssertionError");
    }

    private boolean typesMatch(VariableElement field, VariableElement param) {
        return symbols.erasedTypeName(field.asType()).equals(symbols.erasedTypeName(param.asType()));
    }

    private static boolean isExtendsObject(TypeElement te) {
        var sup = te.getSuperclass();
        if (sup == null || sup.getKind() == TypeKind.NONE) return true;
        return sup instanceof DeclaredType dt
                && dt.asElement() instanceof TypeElement ste
                && ste.getQualifiedName().toString().equals("java.lang.Object");
    }

    private boolean implementsExternalizable(TypeElement te) {
        for (var iface : te.getInterfaces()) {
            if (symbols.erasedTypeName(iface).equals("java.io.Externalizable")) return true;
        }
        return false;
    }

    private static boolean containsSynchronizedBlock(BlockTree body) {
        if (body == null) return false;
        var found = new boolean[]{false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void p) {
                return found[0] ? null : super.scan(tree, p);
            }

            @Override
            public Void visitSynchronized(SynchronizedTree node, Void p) {
                found[0] = true;
                return null;
            }
        }.scan(body, null);
        return found[0];
    }

    private static boolean hasNonOverrideAnnotation(List<AnnotationFact> annos) {
        for (var a : annos) {
            if (!a.fqName().equals("java.lang.Override") && !a.simpleName().equals("Override")) return true;
        }
        return false;
    }

    private boolean isMainMethod(ExecutableElement ee) {
        return ee.getSimpleName().contentEquals("main")
                && ee.getModifiers().contains(Modifier.PUBLIC)
                && ee.getReturnType().getKind() == TypeKind.VOID
                && ee.getParameters().size() == 1
                && symbols.erasedTypeName(ee.getParameters().get(0).asType()).equals("java.lang.String[]");
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}

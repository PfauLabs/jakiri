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
        var fields = scanFieldsAndInitBlocks(node, classPath, te, locator);
        var members = scanMembers(node, classPath, te, fields, locator);
        var isInnerNonStatic = te.getNestingKind() == NestingKind.MEMBER
                && !te.getModifiers().contains(Modifier.STATIC);

        return new ClassStructureFact(
                classKey,
                isExtendsObject(te),
                isInnerNonStatic,
                te.getModifiers().contains(Modifier.SEALED),
                fields.hasSynchronized || members.hasSynchronized,
                implementsExternalizable(te) || members.hasCustomSerialization,
                fields.hasInstanceInitBlock,
                members.hasNative,
                extractLombokSimpleNames(classAnnos),
                fields.instanceFields,
                fields.staticFieldCount,
                members.staticMethodCount,
                members.instanceMethodCount,
                fields.loggerFields,
                members.constructors,
                members.accessors,
                members.hasBoilerplateEquals,
                members.equalsPos,
                members.hasBoilerplateHashCode,
                members.hasBoilerplateToString,
                members.toStringPos,
                members.builderCandidates
        );
    }

    private FieldScan scanFieldsAndInitBlocks(
            ClassTree node, TreePath classPath, TypeElement te, SourceLocator locator
    ) {
        var scan = new FieldScan();
        for (var member : node.getMembers()) {
            if (member instanceof BlockTree bt) {
                if (!bt.isStatic()) scan.hasInstanceInitBlock = true;
                if (containsSynchronizedBlock(bt)) scan.hasSynchronized = true;
            } else if (member instanceof VariableTree vt) {
                recordField(vt, new TreePath(classPath, vt), te, locator, scan);
            }
        }
        return scan;
    }

    private void recordField(
            VariableTree vt, TreePath memberPath, TypeElement te, SourceLocator locator, FieldScan scan
    ) {
        if (!(trees.getElement(memberPath) instanceof VariableElement ve) || ve.getKind() != ElementKind.FIELD) {
            return;
        }
        var annos = symbols.extractAnnotations(vt.getModifiers(), ve);
        if (!methodMatcher.isHandWrittenField(vt, ve, annos, locator)) return;

        if (ve.getModifiers().contains(Modifier.STATIC)) {
            scan.staticFieldCount++;
            if (ve.getModifiers().contains(Modifier.PRIVATE) && ve.getModifiers().contains(Modifier.FINAL)) {
                var lk = detectLoggerKind(vt, memberPath, ve, te);
                if (lk != null) {
                    var fieldName = ve.getSimpleName().toString();
                    scan.loggerFields.add(new LoggerFieldFact(
                            fieldName, symbols.symbolKey(ve), lk, locator.namePos(vt, fieldName)
                    ));
                }
            }
            return;
        }

        var fieldName = ve.getSimpleName().toString();
        var fieldLombok = new TreeSet<String>();
        var fieldOther = new TreeSet<String>();
        var nonNull = false;
        for (var a : annos) {
            if (NON_NULL_SIMPLE_NAMES.contains(a.simpleName())) nonNull = true;
            if (a.fqName().startsWith("lombok.")) fieldLombok.add(a.simpleName());
            else fieldOther.add(a.fqName());
        }
        var isFinal = ve.getModifiers().contains(Modifier.FINAL);
        var hasInit = vt.getInitializer() != null;
        if (!hasInit && (isFinal || nonNull)) scan.requiredFieldNames.add(fieldName);
        if (!(isFinal && hasInit)) scan.allLombokFieldNames.add(fieldName);
        scan.instanceFields.add(new FieldStructureFact(
                fieldName, symbols.symbolKey(ve), symbols.erasedTypeName(ve.asType()),
                SymbolKeys.visibilityOf(ve.getModifiers()), isFinal,
                ve.getModifiers().contains(Modifier.VOLATILE),
                ve.getModifiers().contains(Modifier.TRANSIENT),
                hasInit, fieldLombok, fieldOther
        ));
        scan.instanceFieldEls.put(fieldName, ve);
    }

    private MemberScan scanMembers(
            ClassTree node, TreePath classPath, TypeElement te, FieldScan fields, SourceLocator locator
    ) {
        var scan = new MemberScan();
        for (var member : node.getMembers()) {
            if (member instanceof MethodTree mt) {
                recordMethodOrCtor(mt, new TreePath(classPath, mt), te, fields, locator, scan);
            } else if (member instanceof ClassTree nestedCt) {
                var nestedPath = new TreePath(classPath, nestedCt);
                if (trees.getElement(nestedPath) instanceof TypeElement nestedTe) {
                    var bc = methodMatcher.detectBuilderCandidate(
                            nestedCt, nestedPath, nestedTe, te, fields.instanceFields, locator
                    );
                    if (bc != null) scan.builderCandidates.add(bc);
                }
            }
        }
        return scan;
    }

    private void recordMethodOrCtor(
            MethodTree mt, TreePath memberPath, TypeElement te, FieldScan fields, SourceLocator locator, MemberScan scan
    ) {
        if (!(trees.getElement(memberPath) instanceof ExecutableElement ee)) return;
        var annos = symbols.extractAnnotations(mt.getModifiers(), ee);
        var isCtor = ee.getKind() == ElementKind.CONSTRUCTOR;
        var displayName = isCtor ? te.getSimpleName().toString() : ee.getSimpleName().toString();
        if (!methodMatcher.isHandWrittenMethodOrCtor(mt, ee, annos, displayName, locator)) return;

        if (ee.getModifiers().contains(Modifier.SYNCHRONIZED) || containsSynchronizedBlock(mt.getBody())) {
            scan.hasSynchronized = true;
        }
        if (ee.getModifiers().contains(Modifier.NATIVE)) scan.hasNative = true;

        if (isCtor) {
            scan.constructors.add(analyzeConstructor(mt, memberPath, ee, te, annos, fields, locator));
            return;
        }
        if (ee.getModifiers().contains(Modifier.STATIC)) {
            scan.staticMethodCount++;
            return;
        }

        scan.instanceMethodCount++;
        if (SERIALIZATION_METHODS.contains(displayName)) scan.hasCustomSerialization = true;

        var acc = detectAccessor(mt, memberPath, ee, te, annos, fields.instanceFieldEls, locator);
        if (acc != null) {
            scan.accessors.add(acc);
        } else if (!fields.instanceFields.isEmpty() && mt.getBody() != null) {
            recordObjectBoilerplate(mt, memberPath, ee, te, fields.instanceFields, locator, scan);
        }
    }

    private void recordObjectBoilerplate(
            MethodTree mt, TreePath memberPath, ExecutableElement ee, TypeElement te,
            List<FieldStructureFact> instanceFields, SourceLocator locator, MemberScan scan
    ) {
        if (methodMatcher.isEqualsSignature(ee)
                && methodMatcher.isBoilerplateEquals(mt, memberPath, te, instanceFields)) {
            scan.hasBoilerplateEquals = true;
            scan.equalsPos = locator.namePos(mt, "equals");
        } else if (BoilerplateMethodMatcher.isHashCodeSignature(ee)
                && methodMatcher.isBoilerplateHashCode(mt, memberPath, te, instanceFields)) {
            scan.hasBoilerplateHashCode = true;
        } else if (methodMatcher.isToStringSignature(ee)
                && methodMatcher.isBoilerplateToString(mt, memberPath, te, instanceFields)) {
            scan.hasBoilerplateToString = true;
            scan.toStringPos = locator.namePos(mt, "toString");
        }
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
            List<AnnotationFact> annos, FieldScan fields, SourceLocator locator
    ) {
        var paramEls = ee.getParameters();
        var paramCount = paramEls.size();
        var hasAnnotatedParams = mt.getParameters().stream()
                .anyMatch(pt -> pt.getModifiers() != null && !pt.getModifiers().getAnnotations().isEmpty());

        var header = parseCtorHeader(mt);
        var bodyPath = mt.getBody() != null ? new TreePath(ctorPath, mt.getBody()) : ctorPath;
        var isEmptyBody = !header.callsSuperWithArgs() && !header.callsThis() && header.remaining().isEmpty();
        var isUnsupportedThrowOnly = !header.callsSuperWithArgs() && !header.callsThis()
                && header.remaining().size() == 1
                && isUnsupportedThrowStmt(header.remaining().get(0), bodyPath);

        var match = matchConstructorAssignments(header, bodyPath, paramEls, owner, fields.instanceFields.size());

        return new CtorStructureFact(
                symbols.symbolKey(ee),
                SymbolKeys.visibilityOf(ee.getModifiers()),
                locator.namePos(mt, owner.getSimpleName().toString()),
                paramCount,
                !annos.isEmpty(),
                hasAnnotatedParams,
                header.callsSuperWithArgs(),
                header.callsThis(),
                isEmptyBody,
                isUnsupportedThrowOnly,
                match.pureOk(),
                match.pureOk() && !fields.requiredFieldNames.isEmpty()
                        && match.pureFieldNames().equals(fields.requiredFieldNames),
                match.pureOk() && !fields.allLombokFieldNames.isEmpty()
                        && match.pureFieldNames().equals(fields.allLombokFieldNames),
                match.recordCanonical(),
                header.callsThis() && header.remaining().isEmpty()
        );
    }

    private static CtorHeader parseCtorHeader(MethodTree mt) {
        var stmts = mt.getBody() != null ? mt.getBody().getStatements() : List.<StatementTree>of();
        if (!stmts.isEmpty() && stmts.get(0) instanceof ExpressionStatementTree est
                && est.getExpression() instanceof MethodInvocationTree mi
                && mi.getMethodSelect() instanceof IdentifierTree id) {
            var name = id.getName().toString();
            if (name.equals("super")) {
                return new CtorHeader(!mi.getArguments().isEmpty(), false, stmts.subList(1, stmts.size()));
            }
            if (name.equals("this")) {
                return new CtorHeader(false, true, stmts.subList(1, stmts.size()));
            }
        }
        return new CtorHeader(false, false, stmts);
    }

    private CtorAssignmentMatch matchConstructorAssignments(
            CtorHeader header, TreePath bodyPath, List<? extends VariableElement> paramEls,
            TypeElement owner, int instanceFieldCount
    ) {
        var paramCount = paramEls.size();
        var pureOk = !header.callsSuperWithArgs() && !header.callsThis()
                && paramCount > 0 && header.remaining().size() == paramCount;
        var recordOk = !header.callsSuperWithArgs() && !header.callsThis()
                && paramCount > 0 && paramCount == instanceFieldCount;
        if (!pureOk && !recordOk) {
            return new CtorAssignmentMatch(false, List.of(), false);
        }

        var paramIndexByEl = new HashMap<Element, Integer>(paramCount * 2);
        for (var i = 0; i < paramCount; i++) paramIndexByEl.put(paramEls.get(i), i);

        var pureByParam = new String[paramCount];
        var recordByParam = new String[paramCount];
        var pureAssigned = new HashSet<String>();
        var recordAssigned = new HashSet<String>();

        for (var stmt : header.remaining()) {
            var stmtPath = new TreePath(bodyPath, stmt);
            if (!(stmt instanceof ExpressionStatementTree est) || !(est.getExpression() instanceof AssignmentTree at)) {
                pureOk = false;
                if (recordOk && !isRecordCompatibleGuard(stmt, stmtPath)) recordOk = false;
                continue;
            }
            var atPath = new TreePath(stmtPath, at);
            var fieldEl = methodMatcher.resolveOwnInstanceField(at.getVariable(), atPath, owner);
            if (fieldEl == null) {
                return new CtorAssignmentMatch(false, List.of(), false);
            }
            var fieldName = fieldEl.getSimpleName().toString();
            var rhsPath = new TreePath(atPath, at.getExpression());
            var directParam = resolveDirectParam(at.getExpression(), rhsPath, paramIndexByEl);
            if (directParam != null) {
                pureOk = recordSlot(pureOk, pureByParam, pureAssigned, directParam, fieldName);
                recordOk = recordOk && typesMatch(fieldEl, paramEls.get(directParam))
                        && recordSlot(true, recordByParam, recordAssigned, directParam, fieldName);
            } else {
                pureOk = false;
                var wrappedParam = resolveValidatedOrCopiedParam(at.getExpression(), rhsPath, paramIndexByEl);
                recordOk = recordOk && wrappedParam != null && typesMatch(fieldEl, paramEls.get(wrappedParam))
                        && recordSlot(true, recordByParam, recordAssigned, wrappedParam, fieldName);
            }
        }

        var pureNames = pureOk && allSlotsFilled(pureByParam) ? List.of(pureByParam) : List.<String>of();
        var recordCanonical = recordOk && recordAssigned.size() == instanceFieldCount && allSlotsFilled(recordByParam);
        return new CtorAssignmentMatch(!pureNames.isEmpty(), pureNames, recordCanonical);
    }

    private static boolean recordSlot(
            boolean enabled, String[] slots, Set<String> seenFields, int idx, String fieldName
    ) {
        if (!enabled || slots[idx] != null || !seenFields.add(fieldName)) return false;
        slots[idx] = fieldName;
        return true;
    }

    private static boolean allSlotsFilled(String[] slots) {
        for (var s : slots) {
            if (s == null) return false;
        }
        return true;
    }

    private AccessorFact detectAccessor(
            MethodTree mt, TreePath methodPath, ExecutableElement ee, TypeElement owner,
            List<AnnotationFact> annos, Map<String, VariableElement> instanceFieldEls, SourceLocator locator
    ) {
        if (mt.getBody() == null) return null;
        var stmts = mt.getBody().getStatements();
        var bodyPath = new TreePath(methodPath, mt.getBody());
        var params = ee.getParameters();
        if (params.isEmpty()) {
            return detectGetter(mt, bodyPath, stmts, ee, owner, annos, instanceFieldEls, locator);
        }
        if (params.size() == 1) {
            return detectSetter(mt, bodyPath, stmts, ee, owner, annos, instanceFieldEls, locator);
        }
        return null;
    }

    private AccessorFact detectGetter(
            MethodTree mt, TreePath bodyPath, List<? extends StatementTree> stmts, ExecutableElement ee,
            TypeElement owner, List<AnnotationFact> annos, Map<String, VariableElement> instanceFieldEls, SourceLocator locator
    ) {
        if (stmts.size() != 1 || !(stmts.get(0) instanceof ReturnTree rt) || rt.getExpression() == null) return null;
        var fieldEl = methodMatcher.resolveOwnInstanceField(rt.getExpression(), new TreePath(bodyPath, rt), owner);
        if (fieldEl == null) return null;
        var fieldName = fieldEl.getSimpleName().toString();
        if (!instanceFieldEls.containsKey(fieldName)) return null;

        var methodName = ee.getSimpleName().toString();
        var style = classifyGetterStyle(methodName, fieldName, fieldEl);
        if (style == null) return null;
        return buildAccessorFact(mt, ee, annos, methodName, fieldName, style,
                types.isSameType(ee.getReturnType(), fieldEl.asType()), locator);
    }

    private AccessorFact detectSetter(
            MethodTree mt, TreePath bodyPath, List<? extends StatementTree> stmts, ExecutableElement ee,
            TypeElement owner, List<AnnotationFact> annos, Map<String, VariableElement> instanceFieldEls, SourceLocator locator
    ) {
        if ((stmts.size() != 1 && stmts.size() != 2)
                || !(stmts.get(0) instanceof ExpressionStatementTree est)
                || !(est.getExpression() instanceof AssignmentTree at)) {
            return null;
        }
        var paramEl = ee.getParameters().get(0);
        var atPath = new TreePath(new TreePath(bodyPath, est), at);
        var fieldEl = methodMatcher.resolveOwnInstanceField(at.getVariable(), atPath, owner);
        if (fieldEl == null || fieldEl.getModifiers().contains(Modifier.FINAL)) return null;
        var fieldName = fieldEl.getSimpleName().toString();
        if (!instanceFieldEls.containsKey(fieldName)
                || !methodMatcher.resolvesToElement(at.getExpression(), new TreePath(atPath, at.getExpression()), paramEl)) {
            return null;
        }

        var methodName = ee.getSimpleName().toString();
        var style = classifySetterStyle(stmts, ee, owner, methodName, fieldName);
        if (style == null) return null;
        return buildAccessorFact(mt, ee, annos, methodName, fieldName, style,
                types.isSameType(paramEl.asType(), fieldEl.asType()), locator);
    }

    private AccessorFact buildAccessorFact(
            MethodTree mt, ExecutableElement ee, List<AnnotationFact> annos,
            String methodName, String fieldName, AccessorStyle style, boolean typeMatches, SourceLocator locator
    ) {
        var isOverride = !symbols.collectOverriddenKeys(ee).isEmpty()
                || SymbolKeys.hasAnnotation(annos, "java.lang.Override");
        return new AccessorFact(
                methodName, fieldName, style, SymbolKeys.visibilityOf(ee.getModifiers()),
                isOverride, hasNonOverrideAnnotation(annos), ee.getModifiers().contains(Modifier.SYNCHRONIZED),
                typeMatches, locator.namePos(mt, methodName)
        );
    }

    private AccessorStyle classifySetterStyle(
            List<? extends StatementTree> stmts, ExecutableElement ee, TypeElement owner,
            String methodName, String fieldName
    ) {
        if (stmts.size() == 1 && ee.getReturnType().getKind() == TypeKind.VOID) {
            return methodName.equals("set" + capitalize(fieldName)) ? AccessorStyle.STANDARD_SET : null;
        }
        if (stmts.size() == 2 && stmts.get(1) instanceof ReturnTree rt
                && rt.getExpression() instanceof IdentifierTree id && id.getName().contentEquals("this")
                && symbols.erasedTypeName(ee.getReturnType()).equals(owner.getQualifiedName().toString())) {
            if (methodName.equals("set" + capitalize(fieldName))) return AccessorStyle.CHAINED_SET;
            if (methodName.equals(fieldName)) return AccessorStyle.FLUENT_SET;
        }
        return null;
    }

    private static AccessorStyle classifyGetterStyle(String methodName, String fieldName, VariableElement fieldEl) {
        var isPrimitiveBoolean = fieldEl.asType().getKind() == TypeKind.BOOLEAN;
        // Lombok standard @Getter generates `isFoo()` (not `isIsFoo()`) for `boolean isFoo` fields.
        if (isPrimitiveBoolean && fieldName.length() > 2 && fieldName.startsWith("is")
                && Character.isUpperCase(fieldName.charAt(2)) && methodName.equals(fieldName)) {
            return AccessorStyle.STANDARD_IS;
        }
        if (methodName.equals(fieldName)) return AccessorStyle.FLUENT_GET;
        var cap = capitalize(fieldName);
        if (methodName.equals("get" + cap)) return AccessorStyle.STANDARD_GET;
        if (isPrimitiveBoolean && methodName.equals("is" + cap)) {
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
            return trees.getElement(new TreePath(stmtPath, mi)) instanceof ExecutableElement callee
                    && callee.getEnclosingElement() instanceof TypeElement te
                    && VALIDATION_OWNERS.contains(te.getQualifiedName().toString());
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

    private static Set<String> extractLombokSimpleNames(List<AnnotationFact> annos) {
        var names = new TreeSet<String>();
        for (var a : annos) {
            if (a.fqName().startsWith("lombok.")) names.add(a.simpleName());
        }
        return names;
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
        var scanner = new SynchronizedFinder();
        scanner.scan(body, null);
        return scanner.found;
    }

    private static boolean hasNonOverrideAnnotation(List<AnnotationFact> annos) {
        for (var a : annos) {
            if (!a.fqName().equals("java.lang.Override") && !a.simpleName().equals("Override")) return true;
        }
        return false;
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private record CtorHeader(boolean callsSuperWithArgs, boolean callsThis, List<? extends StatementTree> remaining) {}

    private record CtorAssignmentMatch(boolean pureOk, List<String> pureFieldNames, boolean recordCanonical) {}

    private static final class FieldScan {
        final List<FieldStructureFact> instanceFields = new ArrayList<>();
        final Map<String, VariableElement> instanceFieldEls = new HashMap<>();
        final List<String> requiredFieldNames = new ArrayList<>();
        final List<String> allLombokFieldNames = new ArrayList<>();
        final List<LoggerFieldFact> loggerFields = new ArrayList<>();
        int staticFieldCount;
        boolean hasInstanceInitBlock;
        boolean hasSynchronized;
    }

    private static final class MemberScan {
        final List<CtorStructureFact> constructors = new ArrayList<>();
        final List<AccessorFact> accessors = new ArrayList<>();
        final List<BuilderCandidateFact> builderCandidates = new ArrayList<>();
        int staticMethodCount;
        int instanceMethodCount;
        boolean hasSynchronized;
        boolean hasCustomSerialization;
        boolean hasNative;
        boolean hasBoilerplateEquals;
        Pos equalsPos;
        boolean hasBoilerplateHashCode;
        boolean hasBoilerplateToString;
        Pos toStringPos;
    }

    private static final class SynchronizedFinder extends TreeScanner<Void, Void> {
        boolean found;

        @Override
        public Void scan(Tree tree, Void p) {
            return found ? null : super.scan(tree, p);
        }

        @Override
        public Void visitSynchronized(SynchronizedTree node, Void p) {
            found = true;
            return null;
        }
    }
}

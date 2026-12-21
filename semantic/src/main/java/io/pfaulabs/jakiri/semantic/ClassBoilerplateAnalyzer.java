package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.SynchronizedTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.AccessorFact;
import io.pfaulabs.jakiri.semantic.Facts.AccessorStyle;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.BuilderCandidateFact;
import io.pfaulabs.jakiri.semantic.Facts.ClassStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.CtorStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.FieldStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.LoggerFieldFact;
import io.pfaulabs.jakiri.semantic.Facts.LoggerKind;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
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
import org.jspecify.annotations.Nullable;

/**
 * Extracts pointer-free structural facts about concrete classes (fields, constructors, trivial
 * accessors, loggers, boilerplate Object methods, and hand-written Builder classes) while strictly
 * filtering out javac-synthesized and Lombok-generated AST nodes even without {@code lombok.config}.
 */
final class ClassBoilerplateAnalyzer {
    private static final Set<String> SERIALIZATION_METHODS =
            Set.of("readObject", "writeObject", "readResolve", "writeReplace", "readObjectNoData");
    private static final Set<String> DEFENSIVE_COPY_METHODS = Set.of(
            "requireNonNull",
            "copyOf",
            "unmodifiableList",
            "unmodifiableSet",
            "unmodifiableMap",
            "unmodifiableCollection",
            "unmodifiableSortedSet",
            "unmodifiableSortedMap",
            "unmodifiableNavigableSet",
            "unmodifiableNavigableMap",
            "clone");
    private static final Set<String> VALIDATION_OWNERS = Set.of(
            "java.util.Objects",
            "com.google.common.base.Preconditions",
            "org.springframework.util.Assert",
            "org.apache.commons.lang3.Validate");

    private enum LoggerArgKind {
        CLASS_LITERAL,
        CLASS_LITERAL_OR_EMPTY,
        CLASS_GET_NAME
    }

    private record LoggerSpec(
            LoggerKind kind, String fieldType, String factoryOwner, String factoryMethod, LoggerArgKind argKind) {}

    private static final List<LoggerSpec> LOGGER_SPECS = List.of(
            new LoggerSpec(
                    LoggerKind.SLF4J,
                    "org.slf4j.Logger",
                    "org.slf4j.LoggerFactory",
                    "getLogger",
                    LoggerArgKind.CLASS_LITERAL),
            new LoggerSpec(
                    LoggerKind.LOG4J2,
                    "org.apache.logging.log4j.Logger",
                    "org.apache.logging.log4j.LogManager",
                    "getLogger",
                    LoggerArgKind.CLASS_LITERAL_OR_EMPTY),
            new LoggerSpec(
                    LoggerKind.JUL,
                    "java.util.logging.Logger",
                    "java.util.logging.Logger",
                    "getLogger",
                    LoggerArgKind.CLASS_GET_NAME),
            new LoggerSpec(
                    LoggerKind.COMMONS_LOG,
                    "org.apache.commons.logging.Log",
                    "org.apache.commons.logging.LogFactory",
                    "getLog",
                    LoggerArgKind.CLASS_LITERAL),
            new LoggerSpec(
                    LoggerKind.JBOSS_LOG,
                    "org.jboss.logging.Logger",
                    "org.jboss.logging.Logger",
                    "getLogger",
                    LoggerArgKind.CLASS_LITERAL));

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
            SourceLocator locator) {
        var fields = scanFieldsAndInitBlocks(node, classPath, te, locator);
        var members = scanMembers(node, classPath, te, fields, locator);
        var isInnerNonStatic =
                te.getNestingKind() == NestingKind.MEMBER && !te.getModifiers().contains(Modifier.STATIC);

        return ClassStructureFact.builder()
                .classKey(classKey)
                .extendsObject(isExtendsObject(te))
                .isInnerNonStatic(isInnerNonStatic)
                .isSealed(te.getModifiers().contains(Modifier.SEALED))
                .hasSynchronizedMembers(fields.hasSynchronized || members.hasSynchronized)
                .hasCustomSerialization(implementsExternalizable(te) || members.hasCustomSerialization)
                .hasInstanceInitializerBlock(fields.hasInstanceInitBlock)
                .hasNativeMethods(members.hasNative)
                .lombokAnnotations(extractLombokSimpleNames(classAnnos))
                .instanceFields(fields.instanceFields)
                .staticFieldCount(fields.staticFieldCount)
                .staticMethodCount(members.staticMethodCount)
                .instanceMethodCount(members.instanceMethodCount)
                .loggerFields(fields.loggerFields)
                .constructors(members.constructors)
                .accessors(members.accessors)
                .hasBoilerplateEquals(members.hasBoilerplateEquals)
                .equalsPos(members.equalsPos)
                .hasBoilerplateHashCode(members.hasBoilerplateHashCode)
                .hasBoilerplateToString(members.hasBoilerplateToString)
                .toStringPos(members.toStringPos)
                .builderCandidates(members.builderCandidates)
                .build();
    }

    private FieldScan scanFieldsAndInitBlocks(
            ClassTree node, TreePath classPath, TypeElement te, SourceLocator locator) {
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
            VariableTree vt, TreePath memberPath, TypeElement te, SourceLocator locator, FieldScan scan) {
        if (!(trees.getElement(memberPath) instanceof VariableElement ve) || ve.getKind() != ElementKind.FIELD) {
            return;
        }
        var annos = symbols.extractAnnotations(vt.getModifiers(), ve, memberPath);
        if (!methodMatcher.isHandWrittenField(vt, ve, annos, locator)) return;

        if (ve.getModifiers().contains(Modifier.STATIC)) {
            scan.staticFieldCount++;
            if (ve.getModifiers().contains(Modifier.PRIVATE)
                    && ve.getModifiers().contains(Modifier.FINAL)) {
                var lk = detectLoggerKind(vt, memberPath, ve, te);
                if (lk != null) {
                    var fieldName = ve.getSimpleName().toString();
                    scan.loggerFields.add(
                            new LoggerFieldFact(fieldName, symbols.memberKey(ve), lk, locator.namePos(vt, fieldName)));
                }
            }
            return;
        }

        var fieldName = ve.getSimpleName().toString();
        var fieldLombok = new TreeSet<String>();
        var nonNull = false;
        for (var a : annos) {
            if (a.fqName().equals("lombok.NonNull")) nonNull = true;
            if (a.fqName().startsWith("lombok.")) fieldLombok.add(a.simpleName());
        }
        var isFinal = ve.getModifiers().contains(Modifier.FINAL);
        var isTransient = ve.getModifiers().contains(Modifier.TRANSIENT);
        var hasInit = vt.getInitializer() != null;
        if (!hasInit && (isFinal || nonNull)) scan.requiredFieldNames.add(fieldName);
        if (!(isFinal && hasInit)) scan.allLombokFieldNames.add(fieldName);
        if (!isTransient) scan.nonTransientFieldNames.add(fieldName);
        scan.instanceFields.add(FieldStructureFact.builder()
                .name(fieldName)
                .key(symbols.memberKey(ve))
                .typeFq(symbols.erasedTypeName(ve.asType()))
                .visibility(SymbolKeys.visibilityOf(ve.getModifiers()))
                .isFinal(isFinal)
                .isVolatile(ve.getModifiers().contains(Modifier.VOLATILE))
                .isTransient(isTransient)
                .hasInitializer(hasInit)
                .lombokAnnotations(fieldLombok)
                .build());
        scan.instanceFieldEls.put(fieldName, ve);
    }

    private MemberScan scanMembers(
            ClassTree node, TreePath classPath, TypeElement te, FieldScan fields, SourceLocator locator) {
        var scan = new MemberScan();
        for (var member : node.getMembers()) {
            if (member instanceof MethodTree mt) {
                recordMethodOrCtor(mt, new TreePath(classPath, mt), te, fields, locator, scan);
            } else if (member instanceof ClassTree nestedCt) {
                var nestedPath = new TreePath(classPath, nestedCt);
                if (trees.getElement(nestedPath) instanceof TypeElement nestedTe) {
                    var bc = methodMatcher.detectBuilderCandidate(
                            nestedCt, nestedPath, nestedTe, te, fields.instanceFields, locator);
                    if (bc != null) scan.builderCandidates.add(bc);
                }
            }
        }
        return scan;
    }

    private void recordMethodOrCtor(
            MethodTree mt,
            TreePath memberPath,
            TypeElement te,
            FieldScan fields,
            SourceLocator locator,
            MemberScan scan) {
        if (!(trees.getElement(memberPath) instanceof ExecutableElement ee)) return;
        var annos = symbols.extractAnnotations(mt.getModifiers(), ee, memberPath);
        var isCtor = ee.getKind() == ElementKind.CONSTRUCTOR;
        var displayName =
                isCtor ? te.getSimpleName().toString() : ee.getSimpleName().toString();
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
        } else if (!fields.nonTransientFieldNames.isEmpty() && mt.getBody() != null) {
            recordObjectBoilerplate(mt, memberPath, ee, te, fields.nonTransientFieldNames, locator, scan);
        }
    }

    private void recordObjectBoilerplate(
            MethodTree mt,
            TreePath memberPath,
            ExecutableElement ee,
            TypeElement te,
            Set<String> expectedFields,
            SourceLocator locator,
            MemberScan scan) {
        if (methodMatcher.isEqualsSignature(ee)
                && methodMatcher.isBoilerplateEquals(mt, memberPath, te, expectedFields)) {
            scan.hasBoilerplateEquals = true;
            scan.equalsPos = locator.namePos(mt, "equals");
        } else if (BoilerplateMethodMatcher.isHashCodeSignature(ee)
                && methodMatcher.isBoilerplateHashCode(mt, memberPath, te, expectedFields)) {
            scan.hasBoilerplateHashCode = true;
        } else if (methodMatcher.isToStringSignature(ee)
                && methodMatcher.isBoilerplateToString(mt, memberPath, te, expectedFields)) {
            scan.hasBoilerplateToString = true;
            scan.toStringPos = locator.namePos(mt, "toString");
        }
    }

    private @Nullable LoggerKind detectLoggerKind(
            VariableTree vt, TreePath varPath, VariableElement ve, TypeElement enclosing) {
        if (!(vt.getInitializer() instanceof MethodInvocationTree call)) return null;
        var callPath = new TreePath(varPath, call);
        if (!(trees.getElement(callPath) instanceof ExecutableElement callee)) {
            return null;
        }
        var ownerFq = SymbolKeys.enclosingTypeFq(callee);
        if (ownerFq.isEmpty()) {
            return null;
        }
        var fieldType = symbols.erasedTypeName(ve.asType());
        var methodName = callee.getSimpleName().toString();
        var enclosingFq = enclosing.getQualifiedName().toString();
        var args = call.getArguments();

        for (var spec : LOGGER_SPECS) {
            if (fieldType.equals(spec.fieldType())
                    && ownerFq.equals(spec.factoryOwner())
                    && methodName.equals(spec.factoryMethod())
                    && matchesLoggerArgs(spec.argKind(), args, callPath, enclosingFq)) {
                return spec.kind();
            }
        }
        return null;
    }

    private boolean matchesLoggerArgs(
            LoggerArgKind argKind, List<? extends ExpressionTree> args, TreePath callPath, String enclosingFq) {
        return switch (argKind) {
            case CLASS_LITERAL -> args.size() == 1 && isClassLiteralOf(args.get(0), callPath, enclosingFq);
            case CLASS_LITERAL_OR_EMPTY ->
                args.isEmpty() || (args.size() == 1 && isClassLiteralOf(args.get(0), callPath, enclosingFq));
            case CLASS_GET_NAME -> args.size() == 1 && isClassGetNameOf(args.get(0), callPath, enclosingFq);
        };
    }

    private boolean isClassLiteralOf(ExpressionTree expr, TreePath parentPath, String targetFq) {
        return expr instanceof MemberSelectTree ms
                && targetFq.equals(AstTrees.classLiteralType(ms, new TreePath(parentPath, ms), trees, symbols));
    }

    private boolean isClassGetNameOf(ExpressionTree expr, TreePath parentPath, String targetFq) {
        if (!(expr instanceof MethodInvocationTree mi)
                || !mi.getArguments().isEmpty()
                || !(mi.getMethodSelect() instanceof MemberSelectTree ms)
                || !ms.getIdentifier().contentEquals("getName")) {
            return false;
        }
        return isClassLiteralOf(ms.getExpression(), new TreePath(new TreePath(parentPath, mi), ms), targetFq);
    }

    private CtorStructureFact analyzeConstructor(
            MethodTree mt,
            TreePath ctorPath,
            ExecutableElement ee,
            TypeElement owner,
            List<AnnotationFact> annos,
            FieldScan fields,
            SourceLocator locator) {
        var paramEls = ee.getParameters();
        var paramCount = paramEls.size();
        var hasAnnotatedParams = mt.getParameters().stream()
                .anyMatch(pt -> pt.getModifiers() != null
                        && !pt.getModifiers().getAnnotations().isEmpty());

        var header = parseCtorHeader(mt);
        var bodyPath = mt.getBody() != null ? new TreePath(ctorPath, mt.getBody()) : ctorPath;
        var hasThrows = !ee.getThrownTypes().isEmpty();
        var isEmptyBody = !hasThrows
                && !header.callsSuperWithArgs()
                && !header.callsThis()
                && header.remaining().isEmpty();
        var isUnsupportedThrowOnly = !header.callsSuperWithArgs()
                && !header.callsThis()
                && header.remaining().size() == 1
                && isUnsupportedThrowStmt(header.remaining().get(0), bodyPath);

        var match = hasThrows
                ? new CtorAssignmentMatch(false, List.of(), false)
                : matchConstructorAssignments(header, bodyPath, paramEls, owner, fields.instanceFields.size());
        var assignsAllRequired = match.pureOk()
                && !fields.requiredFieldNames.isEmpty()
                && match.pureFieldNames().equals(fields.requiredFieldNames);
        var assignsAllLombok = match.pureOk()
                && !fields.allLombokFieldNames.isEmpty()
                && match.pureFieldNames().equals(fields.allLombokFieldNames);
        var recordDelegating =
                !hasThrows && header.callsThis() && header.remaining().isEmpty();

        return CtorStructureFact.builder()
                .key(symbols.executableKey(ee))
                .visibility(SymbolKeys.visibilityOf(ee.getModifiers()))
                .pos(locator.namePos(mt, owner.getSimpleName().toString()))
                .paramCount(paramCount)
                .hasAnnotations(!annos.isEmpty())
                .hasAnnotatedParams(hasAnnotatedParams)
                .callsSuperWithArgs(header.callsSuperWithArgs())
                .callsThis(header.callsThis())
                .isEmptyBody(isEmptyBody)
                .isUnsupportedThrowOnly(isUnsupportedThrowOnly)
                .isPureFieldAssignment(match.pureOk())
                .assignsAllRequiredFieldsInOrder(assignsAllRequired)
                .assignsAllLombokFieldsInOrder(assignsAllLombok)
                .recordCompatibleCanonical(match.recordCanonical())
                .recordCompatibleDelegating(recordDelegating)
                .build();
    }

    private static CtorHeader parseCtorHeader(MethodTree mt) {
        var stmts = mt.getBody() != null ? mt.getBody().getStatements() : List.<StatementTree>of();
        if (!stmts.isEmpty()
                && stmts.get(0) instanceof ExpressionStatementTree est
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
            CtorHeader header,
            TreePath bodyPath,
            List<? extends VariableElement> paramEls,
            TypeElement owner,
            int instanceFieldCount) {
        var paramCount = paramEls.size();
        var pureOk = !header.callsSuperWithArgs()
                && !header.callsThis()
                && paramCount > 0
                && header.remaining().size() == paramCount;
        var recordOk = !header.callsSuperWithArgs()
                && !header.callsThis()
                && paramCount > 0
                && paramCount == instanceFieldCount;
        if (!pureOk && !recordOk) {
            return new CtorAssignmentMatch(false, List.of(), false);
        }

        var paramIndexByEl = new HashMap<Element, Integer>(paramCount * 2);
        for (var i = 0; i < paramCount; i++) paramIndexByEl.put(paramEls.get(i), i);

        var slots = new @Nullable String[paramCount];
        var seenFields = new HashSet<String>();

        for (var stmt : header.remaining()) {
            var stmtPath = new TreePath(bodyPath, stmt);
            if (!(stmt instanceof ExpressionStatementTree est) || !(est.getExpression() instanceof AssignmentTree at)) {
                pureOk = false;
                if (recordOk && !isRecordCompatibleGuard(stmt, stmtPath)) recordOk = false;
                if (!recordOk) return new CtorAssignmentMatch(false, List.of(), false);
                continue;
            }
            var atPath = new TreePath(stmtPath, at);
            var fieldEl = methodMatcher.resolveOwnInstanceField(at.getVariable(), atPath, owner);
            if (fieldEl == null) {
                return new CtorAssignmentMatch(false, List.of(), false);
            }
            var rhsPath = new TreePath(atPath, at.getExpression());
            var paramIdx = resolveDirectParam(rhsPath, paramIndexByEl);
            if (paramIdx == null) {
                pureOk = false;
                paramIdx = recordOk ? resolveValidatedOrCopiedParam(rhsPath, paramIndexByEl) : null;
            }
            var fieldName = fieldEl.getSimpleName().toString();
            if (paramIdx == null || slots[paramIdx] != null || !seenFields.add(fieldName)) {
                return new CtorAssignmentMatch(false, List.of(), false);
            }
            slots[paramIdx] = fieldName;
            if (recordOk && !typesMatch(fieldEl, paramEls.get(paramIdx))) {
                recordOk = false;
            }
            if (!pureOk && !recordOk) {
                return new CtorAssignmentMatch(false, List.of(), false);
            }
        }

        var allFilled = seenFields.size() == paramCount;
        var pureNames = new ArrayList<String>(paramCount);
        if (pureOk && allFilled) {
            for (var s : slots) {
                if (s == null) {
                    pureNames.clear();
                    break;
                }
                pureNames.add(s);
            }
        }
        return new CtorAssignmentMatch(!pureNames.isEmpty(), List.copyOf(pureNames), recordOk && allFilled);
    }

    private @Nullable AccessorFact detectAccessor(
            MethodTree mt,
            TreePath methodPath,
            ExecutableElement ee,
            TypeElement owner,
            List<AnnotationFact> annos,
            Map<String, VariableElement> instanceFieldEls,
            SourceLocator locator) {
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

    private @Nullable AccessorFact detectGetter(
            MethodTree mt,
            TreePath bodyPath,
            List<? extends StatementTree> stmts,
            ExecutableElement ee,
            TypeElement owner,
            List<AnnotationFact> annos,
            Map<String, VariableElement> instanceFieldEls,
            SourceLocator locator) {
        if (stmts.size() != 1 || !(stmts.get(0) instanceof ReturnTree rt) || rt.getExpression() == null) return null;
        var fieldEl = methodMatcher.resolveOwnInstanceField(rt.getExpression(), new TreePath(bodyPath, rt), owner);
        if (fieldEl == null) return null;
        var fieldName = fieldEl.getSimpleName().toString();
        if (!instanceFieldEls.containsKey(fieldName)) return null;

        var methodName = ee.getSimpleName().toString();
        var style = classifyGetterStyle(methodName, fieldName, fieldEl);
        if (style == null) return null;
        return buildAccessorFact(
                mt,
                ee,
                annos,
                methodName,
                fieldName,
                style,
                types.isSameType(ee.getReturnType(), fieldEl.asType()),
                locator);
    }

    private @Nullable AccessorFact detectSetter(
            MethodTree mt,
            TreePath bodyPath,
            List<? extends StatementTree> stmts,
            ExecutableElement ee,
            TypeElement owner,
            List<AnnotationFact> annos,
            Map<String, VariableElement> instanceFieldEls,
            SourceLocator locator) {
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
                || !methodMatcher.resolvesToElement(new TreePath(atPath, at.getExpression()), paramEl)) {
            return null;
        }

        var methodName = ee.getSimpleName().toString();
        var style = classifySetterStyle(stmts, ee, owner, methodName, fieldName);
        if (style == null) return null;
        return buildAccessorFact(
                mt,
                ee,
                annos,
                methodName,
                fieldName,
                style,
                types.isSameType(paramEl.asType(), fieldEl.asType()),
                locator);
    }

    private AccessorFact buildAccessorFact(
            MethodTree mt,
            ExecutableElement ee,
            List<AnnotationFact> annos,
            String methodName,
            String fieldName,
            AccessorStyle style,
            boolean typeMatches,
            SourceLocator locator) {
        var isOverride =
                !symbols.collectOverriddenKeys(ee).isEmpty() || SymbolKeys.hasAnnotation(annos, "java.lang.Override");
        return AccessorFact.builder()
                .methodName(methodName)
                .fieldName(fieldName)
                .style(style)
                .visibility(SymbolKeys.visibilityOf(ee.getModifiers()))
                .isOverride(isOverride)
                .hasAnnotations(hasNonOverrideAnnotation(annos))
                .isSynchronized(ee.getModifiers().contains(Modifier.SYNCHRONIZED))
                .typeMatchesField(typeMatches)
                .pos(locator.namePos(mt, methodName))
                .build();
    }

    private @Nullable AccessorStyle classifySetterStyle(
            List<? extends StatementTree> stmts,
            ExecutableElement ee,
            TypeElement owner,
            String methodName,
            String fieldName) {
        if (stmts.size() == 1 && ee.getReturnType().getKind() == TypeKind.VOID) {
            return methodName.equals("set" + capitalize(fieldName)) ? AccessorStyle.STANDARD_SET : null;
        }
        if (stmts.size() == 2
                && stmts.get(1) instanceof ReturnTree rt
                && rt.getExpression() instanceof IdentifierTree id
                && id.getName().contentEquals("this")
                && symbols.erasedTypeName(ee.getReturnType())
                        .equals(owner.getQualifiedName().toString())) {
            if (methodName.equals("set" + capitalize(fieldName))) return AccessorStyle.CHAINED_SET;
            if (methodName.equals(fieldName)) return AccessorStyle.FLUENT_SET;
        }
        return null;
    }

    private static @Nullable AccessorStyle classifyGetterStyle(
            String methodName, String fieldName, VariableElement fieldEl) {
        var isPrimitiveBoolean = fieldEl.asType().getKind() == TypeKind.BOOLEAN;
        // Lombok standard @Getter generates `isFoo()` (not `isIsFoo()`) for `boolean isFoo` fields.
        if (isPrimitiveBoolean
                && fieldName.length() > 2
                && fieldName.startsWith("is")
                && Character.isUpperCase(fieldName.charAt(2))
                && methodName.equals(fieldName)) {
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

    private @Nullable Integer resolveDirectParam(TreePath exprPath, Map<Element, Integer> paramIndexByEl) {
        var unwrapped = AstTrees.unwrapParensPath(exprPath);
        if (!(unwrapped.getLeaf() instanceof IdentifierTree)) return null;
        var el = trees.getElement(unwrapped);
        return el == null ? null : paramIndexByEl.get(el);
    }

    private @Nullable Integer resolveValidatedOrCopiedParam(TreePath exprPath, Map<Element, Integer> paramIndexByEl) {
        var unwrapped = AstTrees.unwrapParensPath(exprPath);
        var direct = resolveDirectParam(unwrapped, paramIndexByEl);
        if (direct != null) return direct;
        if (unwrapped.getLeaf() instanceof MethodInvocationTree mi
                && trees.getElement(unwrapped) instanceof ExecutableElement callee) {
            var name = callee.getSimpleName().toString();
            if (!DEFENSIVE_COPY_METHODS.contains(name)) return null;
            if (name.equals("clone")
                    && mi.getArguments().isEmpty()
                    && mi.getMethodSelect() instanceof MemberSelectTree ms) {
                return resolveValidatedOrCopiedParam(
                        new TreePath(new TreePath(unwrapped, ms), ms.getExpression()), paramIndexByEl);
            }
            if (!mi.getArguments().isEmpty()) {
                return resolveValidatedOrCopiedParam(
                        new TreePath(unwrapped, mi.getArguments().get(0)), paramIndexByEl);
            }
        }
        return null;
    }

    private boolean isRecordCompatibleGuard(StatementTree stmt, TreePath stmtPath) {
        if (stmt instanceof ExpressionStatementTree est && est.getExpression() instanceof MethodInvocationTree mi) {
            return trees.getElement(new TreePath(stmtPath, mi)) instanceof ExecutableElement callee
                    && VALIDATION_OWNERS.contains(SymbolKeys.enclosingTypeFq(callee));
        }
        return stmt instanceof IfTree it
                && it.getElseStatement() == null
                && AstTrees.isSingleThrow(it.getThenStatement());
    }

    private boolean isUnsupportedThrowStmt(StatementTree stmt, TreePath bodyPath) {
        if (!(stmt instanceof ThrowTree tt) || !(tt.getExpression() instanceof NewClassTree nc)) return false;
        var tm = trees.getTypeMirror(new TreePath(new TreePath(bodyPath, tt), nc));
        if (tm == null) return false;
        var fq = symbols.erasedTypeName(tm);
        return fq.equals("java.lang.UnsupportedOperationException") || fq.equals("java.lang.AssertionError");
    }

    private boolean typesMatch(VariableElement field, VariableElement param) {
        var fieldType = field.asType();
        var paramType = param.asType();
        if (fieldType == null || paramType == null) {
            return false;
        }
        return types.isSameType(fieldType, paramType);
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
        if (sup.getKind() == TypeKind.NONE) return true;
        return sup instanceof DeclaredType dt
                && dt.asElement() instanceof TypeElement ste
                && ste.getQualifiedName().toString().equals("java.lang.Object");
    }

    private boolean implementsExternalizable(TypeElement te) {
        return symbols.isSubtypeOf(te.asType(), "java.io.Externalizable");
    }

    private static boolean containsSynchronizedBlock(@Nullable BlockTree body) {
        if (body == null) return false;
        return new AstTrees.PredicateScanner() {
            @Override
            public Void visitSynchronized(SynchronizedTree node, Void p) {
                return markFound();
            }
        }.matches(body);
    }

    private static boolean hasNonOverrideAnnotation(List<AnnotationFact> annos) {
        for (var a : annos) {
            if (!a.fqName().equals("java.lang.Override") && !a.fqName().equals("Override")) return true;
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
        final Set<String> nonTransientFieldNames = new HashSet<>();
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
        boolean hasBoilerplateHashCode;
        boolean hasBoilerplateToString;

        @Nullable Pos equalsPos;

        @Nullable Pos toStringPos;
    }
}

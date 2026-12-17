package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.deslop.jvm.model.SemanticModels;
import io.pfaulabs.deslop.jvm.scan.ExternalResourceScanner;
import io.pfaulabs.jakiri.semantic.Facts.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * Walks attributed javac {@link CompilationUnitTree}s using only public {@code jdk.compiler} APIs
 * and delegates focused analyses to {@link SymbolKeys}, {@link SourceLocator},
 * {@link CatchAnalyzer}, {@link MethodBodyAnalyzer}, and {@link AsyncAndTimeAnalyzer}.
 */
final class AstExtractor {
    private static final Set<String> COLLECTION_MUTATORS = Set.of(
            "put", "putAll", "putIfAbsent", "add", "addAll", "set", "offer", "push",
            "clear", "remove", "removeAll", "retainAll", "replace",
            "lazySet", "setRelease", "setOpaque", "getAndSet", "append"
    );
    private static final Set<String> EXECUTOR_SUBMIT_METHODS = Set.of(
            "submit", "execute", "invokeAll", "invokeAny"
    );
    private static final Set<String> REFLECTIVE_ANNOTATION_QUERY_METHODS = Set.of(
            "isAnnotationPresent", "getAnnotation", "getDeclaredAnnotation",
            "getAnnotationsByType", "getDeclaredAnnotationsByType"
    );

    private final Trees trees;
    private final SourcePositions positions;
    private final SymbolKeys symbols;
    private final CatchAnalyzer catchAnalyzer;
    private final MethodBodyAnalyzer bodyAnalyzer;
    private final AsyncAndTimeAnalyzer asyncTimeAnalyzer;
    private final ClassBoilerplateAnalyzer boilerplateAnalyzer;

    AstExtractor(Trees trees, Elements elements, Types types, SemanticModels semanticModels) {
        this.trees = trees;
        this.positions = trees.getSourcePositions();
        this.symbols = new SymbolKeys(trees, elements, types);
        this.catchAnalyzer = new CatchAnalyzer(trees, symbols);
        this.bodyAnalyzer = new MethodBodyAnalyzer(trees, symbols);
        this.asyncTimeAnalyzer = new AsyncAndTimeAnalyzer(symbols, semanticModels);
        this.boilerplateAnalyzer = new ClassBoilerplateAnalyzer(trees, types, symbols);
    }

    static final class Collector {
        final List<FileFact> files = new ArrayList<>();
        final List<DeclFact> declarations = new ArrayList<>();
        final List<RefFact> references = new ArrayList<>();
        final List<CallFact> calls = new ArrayList<>();
        final List<CatchFact> catches = new ArrayList<>();
        final List<BlockingCallFact> blockingCalls = new ArrayList<>();
        final List<TimeCallFact> timeCalls = new ArrayList<>();
        final List<PackageDepFact> packageDeps = new ArrayList<>();
        final List<ThrowFact> throwSites = new ArrayList<>();
        final List<MessageMatchFact> messageMatches = new ArrayList<>();
        final List<ClassStructureFact> classStructures = new ArrayList<>();
        final Set<String> jpmsExportedPackages = new TreeSet<>();
        final Set<String> jpmsServiceProviders = new TreeSet<>();
        final Set<String> stringLiteralFqNames = new TreeSet<>();
        boolean hasModuleInfo;
    }

    void extractFile(
            CompilationUnitTree cu,
            String relPath,
            String sourceText,
            boolean isTestUnit,
            boolean fileIsGenerated,
            Collector out
    ) {
        var scan = DirectiveScanner.scan(relPath, sourceText);
        var locator = new SourceLocator(cu, positions, relPath, sourceText, scan.lineTable());
        var generated = fileIsGenerated || scan.isGenerated();
        var pkg = cu.getPackageName() != null ? cu.getPackageName().toString() : "";

        if (cu.getModule() != null) {
            out.hasModuleInfo = true;
            extractModuleInfo(cu.getModule(), out);
        }

        var suppressAnnotations = new ArrayList<SuppressAnnotationFact>();
        new FileWalker(relPath, scan.lines(), locator, pkg, isTestUnit, generated, suppressAnnotations, out)
                .scan(new TreePath(cu), null);

        out.files.add(new FileFact(
                relPath, pkg, scan.codeLines(), generated,
                isTestUnit || isTestPath(relPath), scan.directives(), suppressAnnotations
        ));
    }

    private static void extractModuleInfo(ModuleTree module, Collector out) {
        if (module.getDirectives() == null) return;
        for (var d : module.getDirectives()) {
            switch (d) {
                case ExportsTree e -> out.jpmsExportedPackages.add(e.getPackageName().toString());
                case OpensTree o -> out.jpmsExportedPackages.add(o.getPackageName().toString());
                case ProvidesTree p -> {
                    out.jpmsServiceProviders.add(p.getServiceName().toString());
                    for (var impl : p.getImplementationNames()) {
                        out.jpmsServiceProviders.add(impl.toString());
                    }
                }
                default -> {}
            }
        }
    }

    private static boolean isTestPath(String relPath) {
        var p = relPath.replace('\\', '/');
        return p.contains("/src/test/") || p.startsWith("src/test/")
                || p.contains("/src/androidTest/") || p.startsWith("src/androidTest/")
                || p.contains("/src/integrationTest/") || p.startsWith("src/integrationTest/");
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private final class FileWalker extends TreePathScanner<Void, Void> {
        private final String relPath;
        private final String[] lines;
        private final SourceLocator locator;
        private final String packageName;
        private final boolean isTestUnit;
        private final boolean fileIsGenerated;
        private final List<SuppressAnnotationFact> suppressAnnotations;
        private final Collector out;

        private final Deque<String> declKeyStack = new ArrayDeque<>();
        private final Deque<TypeElement> typeStack = new ArrayDeque<>();
        private final Deque<AsyncContext> asyncStack = new ArrayDeque<>();
        private final Deque<Set<String>> virtualThreadExecutorVarStack = new ArrayDeque<>();
        private final Set<String> recordedPkgDeps = new HashSet<>();
        private final Set<String> emittedRecordComponents = new HashSet<>();
        private final Map<MethodTree, Boolean> methodHasAllOf = new HashMap<>();
        private int blockingSchedulerDepth;
        private int virtualThreadDepth;

        private String currentDeclKey() {
            return declKeyStack.peek();
        }

        @Override
        public Void visitClass(ClassTree node, Void p) {
            if (!(trees.getElement(getCurrentPath()) instanceof TypeElement te)) return super.visitClass(node, p);
            var fqName = te.getQualifiedName().toString();
            if (fqName.isEmpty()) {
                var pos = locator.treePos(node);
                for (var s : symbols.directSupertypesOf(te)) {
                    out.references.add(new RefFact(currentDeclKey(), s, s, RefKind.ANONYMOUS_IMPL, pos, null, false));
                    recordPackageDep(s, pos.line());
                }
                return super.visitClass(node, p);
            }

            var key = symbols.symbolKey(te);
            var kind = declKindOf(te);
            var annos = symbols.extractAnnotations(node.getModifiers(), te, getCurrentPath());
            extractSuppressWarnings(node.getModifiers(), node);

            var synthetic = locator.startOffset(node) < 0 || SymbolKeys.hasAnnotation(annos, "lombok.Generated");
            var generated = fileIsGenerated || SymbolKeys.hasGeneratedAnnotation(annos);

            var declPos = locator.treePos(node);
            var nPos = locator.namePos(node, te.getSimpleName().toString());
            var supers = symbols.directSupertypesOf(te);
            for (var s : supers) {
                out.references.add(new RefFact(key, s, s, RefKind.SUPER, nPos, null, false));
                recordPackageDep(s, nPos.line());
            }

            var ownerKey = typeStack.isEmpty() ? null : symbols.symbolKey(typeStack.peek());
            var ownerFqName = typeStack.isEmpty() ? null : typeStack.peek().getQualifiedName().toString();
            out.declarations.add(new DeclFact(
                    key, kind, te.getSimpleName().toString(), fqName, ownerKey, ownerFqName, packageName,
                    nPos, declPos, SymbolKeys.visibilityOf(te.getModifiers()),
                    te.getModifiers().contains(Modifier.STATIC),
                    te.getModifiers().contains(Modifier.ABSTRACT) || kind == DeclKind.INTERFACE,
                    te.getModifiers().contains(Modifier.FINAL) || kind == DeclKind.RECORD || kind == DeclKind.ENUM,
                    false, synthetic, generated, false, annos, supers, List.of(),
                    null, List.of(), null, true, null
            ));
            if (kind == DeclKind.CLASS && !te.getModifiers().contains(Modifier.ABSTRACT) && !synthetic && !generated
                    && (te.getNestingKind() == NestingKind.TOP_LEVEL || te.getNestingKind() == NestingKind.MEMBER)) {
                out.classStructures.add(
                        boilerplateAnalyzer.analyzeClass(node, getCurrentPath(), te, key, annos, locator));
            }

            declKeyStack.push(key);
            typeStack.push(te);
            try {
                super.visitClass(node, p);
            } finally {
                typeStack.pop();
                declKeyStack.pop();
            }
            if (kind == DeclKind.RECORD) {
                recordMissingRecordComponents(te, key, fqName, nPos, declPos, generated);
            }
            return null;
        }

        private static DeclKind declKindOf(TypeElement te) {
            return switch (te.getKind()) {
                case INTERFACE -> DeclKind.INTERFACE;
                case ENUM -> DeclKind.ENUM;
                case RECORD -> DeclKind.RECORD;
                case ANNOTATION_TYPE -> DeclKind.ANNOTATION;
                default -> DeclKind.CLASS;
            };
        }

        private void recordMissingRecordComponents(
                TypeElement te, String ownerKey, String fqName, Pos nPos, Pos declPos, boolean generated
        ) {
            for (var rc : te.getRecordComponents()) {
                var rcKey = symbols.symbolKey(rc);
                if (rcKey != null && !emittedRecordComponents.add(rcKey)) {
                    continue;
                }
                out.declarations.add(new DeclFact(
                        rcKey, DeclKind.RECORD_COMPONENT, rc.getSimpleName().toString(),
                        fqName + "." + rc.getSimpleName(), ownerKey, fqName, packageName, nPos, declPos,
                        Visibility.PRIVATE, false, false, true, false, false, generated, false,
                        List.of(), List.of(), List.of(), null, List.of(),
                        symbols.toTypeFact(rc.asType(), null, locator), true, null
                ));
            }
        }

        @Override
        public Void visitMethod(MethodTree node, Void p) {
            if (!(trees.getElement(getCurrentPath()) instanceof ExecutableElement ee)
                    || !(ee.getEnclosingElement() instanceof TypeElement owner)) {
                return super.visitMethod(node, p);
            }
            var ownerFq = owner.getQualifiedName().toString();
            if (ownerFq.isEmpty()) {
                var pos = locator.treePos(node);
                for (var supKey : symbols.collectOverriddenKeys(ee)) {
                    var hash = supKey.indexOf('#');
                    if (hash > 0) {
                        out.references.add(new RefFact(currentDeclKey(), supKey, supKey.substring(0, hash), RefKind.OVERRIDE, pos, null, false));
                    }
                }
                return super.visitMethod(node, p);
            }

            var key = symbols.symbolKey(ee);
            var isCtor = ee.getKind() == ElementKind.CONSTRUCTOR;
            var displayName = isCtor ? owner.getSimpleName().toString() : ee.getSimpleName().toString();
            var annos = symbols.extractAnnotations(node.getModifiers(), ee, getCurrentPath());
            extractSuppressWarnings(node.getModifiers(), node);

            var start = locator.startOffset(node);
            var end = locator.endOffset(node);
            var headerIdx = locator.findHeaderIndex(start, end, displayName);
            var synthetic = isSyntheticMethod(ee, annos, displayName, start, end);
            var generated = fileIsGenerated || SymbolKeys.hasGeneratedAnnotation(annos);
            var overridden = symbols.collectOverriddenKeys(ee);
            var isOverride = !overridden.isEmpty() || SymbolKeys.hasAnnotation(annos, "java.lang.Override");

            var declPos = locator.posOfOffsets(start, end);
            var nPos = locator.namePosFromIndex(start, end, displayName, headerIdx);
            var retType = isCtor ? null : symbols.toTypeFact(ee.getReturnType(), node.getModifiers(), locator);
            var params = extractParameters(node, ee);
            var isRecordAccessor = owner.getKind() == ElementKind.RECORD && !isCtor && params.isEmpty()
                    && owner.getRecordComponents().stream().anyMatch(rc -> rc.getSimpleName().equals(ee.getSimpleName()));
            var bodyFact = bodyAnalyzer.analyzeBody(
                    node, getCurrentPath(), key, ee, owner, annos, isCtor, isOverride,
                    isRecordAccessor, isTestUnit, retType, declPos, locator
            );

            out.declarations.add(new DeclFact(
                    key, isCtor ? DeclKind.CONSTRUCTOR : DeclKind.METHOD, displayName,
                    ownerFq + "." + displayName, symbols.symbolKey(owner), ownerFq, packageName, nPos, declPos,
                    SymbolKeys.visibilityOf(ee.getModifiers()),
                    ee.getModifiers().contains(Modifier.STATIC),
                    ee.getModifiers().contains(Modifier.ABSTRACT),
                    ee.getModifiers().contains(Modifier.FINAL),
                    ee.getModifiers().contains(Modifier.NATIVE),
                    synthetic || isRecordAccessor, generated, isOverride, annos, List.of(), overridden,
                    retType, params, null, true, bodyFact
            ));

            var methodAsync = isTestUnit ? null : asyncTimeAnalyzer.detectMethodAsyncContext(ee, overridden);
            declKeyStack.push(key);
            virtualThreadExecutorVarStack.push(new HashSet<>());
            if (methodAsync != null) asyncStack.push(methodAsync);
            try {
                return super.visitMethod(node, p);
            } finally {
                if (methodAsync != null) asyncStack.pop();
                virtualThreadExecutorVarStack.pop();
                declKeyStack.pop();
            }
        }

        private boolean isSyntheticMethod(
                ExecutableElement ee, List<AnnotationFact> annos, String displayName, long start, long end
        ) {
            if (!symbols.isExplicit(ee) || start < 0 || SymbolKeys.hasAnnotation(annos, "lombok.Generated")) {
                return true;
            }
            return ee.getKind() == ElementKind.METHOD && !locator.hasMethodOrCtorHeader(start, end, displayName);
        }

        private List<ParamFact> extractParameters(MethodTree node, ExecutableElement ee) {
            var paramTrees = node.getParameters();
            var paramEls = ee.getParameters();
            var count = Math.min(paramTrees.size(), paramEls.size());
            var params = new ArrayList<ParamFact>(count);
            for (var i = 0; i < count; i++) {
                var pt = paramTrees.get(i);
                var pe = paramEls.get(i);
                var paramAnnos = symbols.extractAnnotations(pt.getModifiers(), pe, new TreePath(getCurrentPath(), pt));
                var annoFqNames = paramAnnos.isEmpty()
                        ? List.<String>of()
                        : paramAnnos.stream().map(AnnotationFact::fqName).toList();
                var metaSet = new TreeSet<String>();
                for (var pa : paramAnnos) {
                    metaSet.addAll(pa.metaAnnotationFqNames());
                }
                params.add(new ParamFact(
                        pe.getSimpleName().toString(), i,
                        symbols.toTypeFact(pe.asType(), pt.getModifiers(), locator),
                        locator.treePos(pt),
                        annoFqNames,
                        metaSet.isEmpty() ? List.of() : List.copyOf(metaSet)
                ));
            }
            return params;
        }

        @Override
        public Void visitVariable(VariableTree node, Void p) {
            var el = trees.getElement(getCurrentPath());
            if (el instanceof VariableElement ve
                    && (ve.getKind() == ElementKind.FIELD
                        || ve.getKind() == ElementKind.ENUM_CONSTANT
                        || ve.getKind() == ElementKind.RECORD_COMPONENT)
                    && ve.getEnclosingElement() instanceof TypeElement owner
                    && !owner.getQualifiedName().toString().isEmpty()) {
                var ownerFq = owner.getQualifiedName().toString();
                var key = symbols.symbolKey(ve);
                var annos = symbols.extractAnnotations(node.getModifiers(), ve, getCurrentPath());
                extractSuppressWarnings(node.getModifiers(), node);

                var isRecordComponent = ve.getKind() == ElementKind.RECORD_COMPONENT
                        || (owner.getKind() == ElementKind.RECORD
                            && ve.getKind() == ElementKind.FIELD
                            && !ve.getModifiers().contains(Modifier.STATIC)
                            && isRecordComponent(owner, ve));
                var declKind = isRecordComponent
                        ? DeclKind.RECORD_COMPONENT
                        : (ve.getKind() == ElementKind.ENUM_CONSTANT ? DeclKind.ENUM_CONSTANT : DeclKind.FIELD);
                if (isRecordComponent && key != null) {
                    emittedRecordComponents.add(key);
                }

                var synthetic = locator.startOffset(node) < 0 || SymbolKeys.hasAnnotation(annos, "lombok.Generated");
                var generated = fileIsGenerated || SymbolKeys.hasGeneratedAnnotation(annos);
                var initPure = node.getInitializer() == null || SourceLocator.isPureExpr(node.getInitializer());

                out.declarations.add(new DeclFact(
                        key, declKind,
                        ve.getSimpleName().toString(), ownerFq + "." + ve.getSimpleName(),
                        symbols.symbolKey(owner), ownerFq, packageName,
                        locator.namePos(node, ve.getSimpleName().toString()), locator.treePos(node),
                        SymbolKeys.visibilityOf(ve.getModifiers()),
                        ve.getModifiers().contains(Modifier.STATIC), false,
                        ve.getModifiers().contains(Modifier.FINAL), false,
                        synthetic, generated, false, annos, List.of(), List.of(), null, List.of(),
                        symbols.toTypeFact(ve.asType(), node.getModifiers(), locator), initPure, null
                ));

                declKeyStack.push(key);
                try {
                    return super.visitVariable(node, p);
                } finally {
                    declKeyStack.pop();
                }
            }
            if (el instanceof VariableElement ve
                    && (ve.getKind() == ElementKind.LOCAL_VARIABLE || ve.getKind() == ElementKind.RESOURCE_VARIABLE)
                    && node.getInitializer() != null
                    && !virtualThreadExecutorVarStack.isEmpty()
                    && isVirtualThreadExecutorInit(node.getInitializer(), getCurrentPath())) {
                virtualThreadExecutorVarStack.peek().add(node.getName().toString());
            }
            return super.visitVariable(node, p);
        }

        private static boolean isRecordComponent(TypeElement owner, VariableElement ve) {
            for (var rc : owner.getRecordComponents()) {
                if (rc.getSimpleName().equals(ve.getSimpleName())) {
                    return true;
                }
            }
            return false;
        }

        private boolean isVirtualThreadExecutorInit(ExpressionTree expr, TreePath parentPath) {
            var cur = expr;
            var curPath = new TreePath(parentPath, expr);
            while (cur instanceof ParenthesizedTree pt) {
                cur = pt.getExpression();
                curPath = new TreePath(curPath, cur);
            }
            if (!(cur instanceof MethodInvocationTree)) {
                return false;
            }
            return trees.getElement(curPath) instanceof ExecutableElement ee
                    && ee.getEnclosingElement() instanceof TypeElement te
                    && asyncTimeAnalyzer.isVirtualThreadExecutorFactory(
                            te.getQualifiedName().toString(),
                            ee.getSimpleName().toString()
                    );
        }

        private boolean isVirtualThreadExecutorVar(String name) {
            for (var scope : virtualThreadExecutorVarStack) {
                if (scope.contains(name)) {
                    return true;
                }
            }
            return false;
        }

        private boolean isVirtualThreadExecutorCall(String methodName, MethodInvocationTree node) {
            if (!EXECUTOR_SUBMIT_METHODS.contains(methodName)
                    || !(node.getMethodSelect() instanceof MemberSelectTree ms)) {
                return false;
            }
            if (ms.getExpression() instanceof IdentifierTree id) {
                return isVirtualThreadExecutorVar(id.getName().toString());
            }
            return isVirtualThreadExecutorInit(ms.getExpression(), new TreePath(getCurrentPath(), ms));
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
            var target = trees.getElement(getCurrentPath());
            var pos = locator.treePos(node);
            var ownerFq = "";
            var methodName = "";

            if (target instanceof ExecutableElement ee) {
                ownerFq = ee.getEnclosingElement() instanceof TypeElement te ? te.getQualifiedName().toString() : "";
                methodName = ee.getSimpleName().toString();
                recordInvocationTarget(node, ee, ownerFq, methodName, pos);
            }

            AsyncContext lambdaAsync = null;
            var entersBlocking = false;
            var downstreamBlockingArgs = false;
            var entersVirtual = false;
            if (!isTestUnit) {
                lambdaAsync = asyncTimeAnalyzer.detectInvocationAsyncContext(ownerFq, methodName, node);
                entersBlocking = asyncTimeAnalyzer.isUpstreamBlockingSchedulerSwitch(methodName, node);
                downstreamBlockingArgs = !entersBlocking
                        && (!asyncStack.isEmpty() || lambdaAsync != null)
                        && asyncTimeAnalyzer.hasDownstreamBlockingSchedulerInReceiver(node);
                entersVirtual = asyncTimeAnalyzer.isVirtualThreadStartCall(ownerFq, methodName, node)
                        || isVirtualThreadExecutorCall(methodName, node);
            }
            if (lambdaAsync != null) asyncStack.push(lambdaAsync);
            if (entersBlocking) blockingSchedulerDepth++;
            if (entersVirtual) virtualThreadDepth++;
            try {
                if (downstreamBlockingArgs) {
                    scan(node.getTypeArguments(), p);
                    scan(node.getMethodSelect(), p);
                    blockingSchedulerDepth++;
                    try {
                        scan(node.getArguments(), p);
                    } finally {
                        blockingSchedulerDepth--;
                    }
                    return null;
                }
                return super.visitMethodInvocation(node, p);
            } finally {
                if (entersVirtual) virtualThreadDepth--;
                if (entersBlocking) blockingSchedulerDepth--;
                if (lambdaAsync != null) asyncStack.pop();
            }
        }

        private void recordInvocationTarget(
                MethodInvocationTree node, ExecutableElement ee, String ownerFq, String methodName, Pos pos
        ) {
            var targetKey = symbols.symbolKey(ee);
            if (targetKey != null) {
                out.references.add(new RefFact(currentDeclKey(), targetKey, ownerFq, RefKind.CALL, pos, null, false));
                recordPackageDep(ownerFq, pos.line());
            }
            recordCollectionMutationIfApplicable(node, methodName, pos);
            recordReflectiveAnnotationQueryIfApplicable(node, ee, ownerFq, methodName, pos);

            var args = node.getArguments();
            var mockedType = AstWriteAndMockHelper.detectMockedType(ownerFq, methodName, args, getCurrentPath(), trees, symbols);
            var reflectiveClass = AstWriteAndMockHelper.detectReflectiveClassLiteral(ownerFq, methodName, args);
            if (reflectiveClass != null) out.stringLiteralFqNames.add(reflectiveClass);
            var skipArgs = (args.isEmpty() && !ee.isVarArgs()) || ownerFq.startsWith("java.");
            if (!skipArgs) {
                out.calls.add(new CallFact(targetKey, classifyArgs(args, ee), mockedType));
            } else if (mockedType != null) {
                out.calls.add(new CallFact(targetKey, List.of(), mockedType));
            }

            var tc = asyncTimeAnalyzer.detectTimeCall(currentDeclKey(), ownerFq, methodName, node, getCurrentPath(), pos);
            if (tc != null) out.timeCalls.add(tc);
            recordBlockingCallIfAsync(ownerFq, methodName, ee, pos);
        }

        private void recordCollectionMutationIfApplicable(MethodInvocationTree node, String methodName, Pos pos) {
            if (!(node.getMethodSelect() instanceof MemberSelectTree ms)
                    || !COLLECTION_MUTATORS.contains(methodName)
                    || !AstWriteAndMockHelper.isStatementResultUnused(getCurrentPath())) {
                return;
            }
            var recvPath = new TreePath(new TreePath(getCurrentPath(), ms), ms.getExpression());
            if (!(trees.getElement(recvPath) instanceof VariableElement ve)
                    || ve.getKind() != ElementKind.FIELD
                    || !AstWriteAndMockHelper.isMutableContainerType(ve.asType(), symbols)) {
                return;
            }
            var fk = symbols.symbolKey(ve);
            if (fk != null) {
                out.references.add(new RefFact(
                        currentDeclKey(), fk,
                        ve.getEnclosingElement() instanceof TypeElement te ? te.getQualifiedName().toString() : "",
                        RefKind.MUTATE_COLLECTION, pos,
                        locator.enclosingStatementPos(getCurrentPath()),
                        SourceLocator.areAllArgsPure(node.getArguments())
                ));
            }
        }

        private void recordReflectiveAnnotationQueryIfApplicable(
                MethodInvocationTree node, ExecutableElement ee, String ownerFq, String methodName, Pos pos) {
            var args = node.getArguments();
            if (args.size() != 1 || !REFLECTIVE_ANNOTATION_QUERY_METHODS.contains(methodName)
                    || !(ee.getEnclosingElement() instanceof TypeElement ownerTe)
                    || !symbols.isSubtypeOf(ownerTe.asType(), "java.lang.reflect.AnnotatedElement")) return;
            var annFq = resolveRuntimeAnnotationArgFq(args.get(0));
            if (annFq == null) return;
            var recvFq = node.getMethodSelect() instanceof MemberSelectTree ms
                    ? symbols.erasedTypeName(trees.getTypeMirror(new TreePath(new TreePath(getCurrentPath(), ms), ms.getExpression())))
                    : "";
            var kind = "java.lang.Class".equals(recvFq.isEmpty() ? ownerFq : recvFq)
                    ? RefKind.REFLECTIVE_TYPE_ANNOTATION_QUERY : RefKind.REFLECTIVE_ANNOTATION_QUERY;
            out.references.add(new RefFact(currentDeclKey(), annFq, annFq, kind, pos, null, false));
        }

        private String resolveRuntimeAnnotationArgFq(ExpressionTree arg) {
            if (!(trees.getTypeMirror(new TreePath(getCurrentPath(), arg)) instanceof DeclaredType dt)
                    || !(dt.asElement() instanceof TypeElement clsTe)
                    || !clsTe.getQualifiedName().contentEquals("java.lang.Class")
                    || dt.getTypeArguments().size() != 1
                    || !(dt.getTypeArguments().get(0) instanceof DeclaredType adt)
                    || !(adt.asElement() instanceof TypeElement annTe)
                    || annTe.getKind() != ElementKind.ANNOTATION_TYPE) return null;
            var fq = annTe.getQualifiedName().toString();
            if (fq.isEmpty()) return null;
            for (var m : annTe.getAnnotationMirrors()) {
                if (m.getAnnotationType().asElement() instanceof TypeElement mte
                        && mte.getQualifiedName().contentEquals("java.lang.annotation.Retention")
                        && m.getElementValues().values().stream().anyMatch(
                                v -> v.getValue() instanceof VariableElement ve && ve.getSimpleName().contentEquals("RUNTIME"))) {
                    return fq;
                }
            }
            return null;
        }

        @Override
        public Void visitNewClass(NewClassTree node, Void p) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                var pos = locator.treePos(node);
                var targetKey = symbols.symbolKey(ee);
                var ownerFq = ee.getEnclosingElement() instanceof TypeElement te ? te.getQualifiedName().toString() : "";
                if (targetKey != null) {
                    out.references.add(new RefFact(currentDeclKey(), targetKey, ownerFq, RefKind.NEW, pos, null, false));
                    if (!ownerFq.isEmpty()) {
                        out.references.add(new RefFact(currentDeclKey(), ownerFq, ownerFq, RefKind.TYPE, pos, null, false));
                        recordPackageDep(ownerFq, pos.line());
                    }
                    var args = node.getArguments();
                    if ((!args.isEmpty() || ee.isVarArgs()) && !ownerFq.startsWith("java.")) {
                        out.calls.add(new CallFact(targetKey, classifyArgs(args, ee), null));
                    }
                }
                var tc = asyncTimeAnalyzer.detectTimeConstructor(currentDeclKey(), ownerFq, node, getCurrentPath(), pos);
                if (tc != null) out.timeCalls.add(tc);
            }
            return super.visitNewClass(node, p);
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
            recordFunctionalTargetType(trees.getTypeMirror(getCurrentPath()), locator.treePos(node));
            return super.visitLambdaExpression(node, p);
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree node, Void p) {
            var pos = locator.treePos(node);
            recordFunctionalTargetType(trees.getTypeMirror(getCurrentPath()), pos);
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                var targetKey = symbols.symbolKey(ee);
                var ownerFq = ee.getEnclosingElement() instanceof TypeElement te ? te.getQualifiedName().toString() : "";
                var methodName = ee.getSimpleName().toString();
                if (targetKey != null) {
                    out.references.add(new RefFact(currentDeclKey(), targetKey, ownerFq, RefKind.METHOD_REF, pos, null, false));
                    recordPackageDep(ownerFq, pos.line());
                }
                recordBlockingCallIfAsync(ownerFq, methodName, ee, pos);
            }
            return super.visitMemberReference(node, p);
        }

        private void recordFunctionalTargetType(TypeMirror tm, Pos pos) {
            if (tm == null) {
                return;
            }
            if (tm.getKind() == TypeKind.DECLARED && tm instanceof DeclaredType dt && dt.asElement() instanceof TypeElement te) {
                var fq = te.getQualifiedName().toString();
                if (!fq.isEmpty()) {
                    out.references.add(new RefFact(currentDeclKey(), fq, fq, RefKind.ANONYMOUS_IMPL, pos, null, false));
                }
            } else if (tm instanceof IntersectionType it) {
                for (var bound : it.getBounds()) {
                    recordFunctionalTargetType(bound, pos);
                }
            }
        }

        private List<ArgNullability> classifyArgs(List<? extends ExpressionTree> args, ExecutableElement ee) {
            var argNulls = new ArrayList<ArgNullability>(args.size());
            var params = ee.getParameters();
            var matchParams = params.size() == args.size();
            for (var i = 0; i < args.size(); i++) {
                if (matchParams && params.get(i).asType().getKind().isPrimitive()) {
                    argNulls.add(ArgNullability.NON_NULL);
                } else {
                    var arg = args.get(i);
                    argNulls.add(bodyAnalyzer.classifyArgNullability(arg, new TreePath(getCurrentPath(), arg)));
                }
            }
            return argNulls;
        }

        private void recordBlockingCallIfAsync(String ownerFq, String methodName, ExecutableElement ee, Pos pos) {
            if (!isTestUnit && !asyncStack.isEmpty() && asyncTimeAnalyzer.isBlockingCall(ownerFq, methodName, ee)
                    && !isCompletedAllOfJoin(ownerFq, methodName, getCurrentPath())) {
                out.blockingCalls.add(new BlockingCallFact(
                        currentDeclKey(), pos, ownerFq + "." + methodName,
                        asyncStack.peek(), blockingSchedulerDepth > 0, virtualThreadDepth > 0
                ));
            }
        }

        @Override
        public Void visitIdentifier(IdentifierTree node, Void p) {
            recordIdentifierOrMemberRef(getCurrentPath(), node);
            return super.visitIdentifier(node, p);
        }

        @Override
        public Void visitMemberSelect(MemberSelectTree node, Void p) {
            if (node.getIdentifier().contentEquals("class")) {
                var tm = trees.getTypeMirror(new TreePath(getCurrentPath(), node.getExpression()));
                if (tm instanceof DeclaredType dt && dt.asElement() instanceof TypeElement te) {
                    var fq = te.getQualifiedName().toString();
                    var pos = locator.treePos(node);
                    out.references.add(new RefFact(currentDeclKey(), fq, fq, RefKind.CLASS_LITERAL, pos, null, false));
                    recordPackageDep(fq, pos.line());
                }
            } else {
                recordIdentifierOrMemberRef(getCurrentPath(), node);
            }
            return super.visitMemberSelect(node, p);
        }

        @Override
        public Void visitAnnotation(AnnotationTree node, Void p) {
            var tm = trees.getTypeMirror(getCurrentPath());
            if (tm instanceof DeclaredType dt && dt.asElement() instanceof TypeElement te) {
                var fq = te.getQualifiedName().toString();
                var pos = locator.treePos(node);
                out.references.add(new RefFact(currentDeclKey(), fq, fq, RefKind.ANNOTATION, pos, null, false));
                recordPackageDep(fq, pos.line());
            }
            return super.visitAnnotation(node, p);
        }

        @Override
        public Void visitLiteral(LiteralTree node, Void p) {
            if (node.getKind() == Tree.Kind.STRING_LITERAL && node.getValue() instanceof String s) {
                ExternalResourceScanner.scanTextForFqNames(s, out.stringLiteralFqNames);
            }
            return super.visitLiteral(node, p);
        }

        @Override
        public Void visitThrow(ThrowTree node, Void p) {
            if (!isTestUnit) {
                var tf = CatchAnalyzer.extractThrowFact(node, currentDeclKey(), locator);
                if (tf != null) out.throwSites.add(tf);
            }
            return super.visitThrow(node, p);
        }

        @Override
        public Void visitTry(TryTree node, Void p) {
            if (!isTestUnit) {
                out.messageMatches.addAll(
                        catchAnalyzer.analyzeTryMessageMatches(node, getCurrentPath(), currentDeclKey(), locator)
                );
            }
            return super.visitTry(node, p);
        }

        @Override
        public Void visitCatch(CatchTree node, Void p) {
            if (!isTestUnit) {
                var cf = catchAnalyzer.analyze(node, getCurrentPath(), currentDeclKey(), locator);
                if (cf != null) out.catches.add(cf);
            }
            return super.visitCatch(node, p);
        }

        private void recordIdentifierOrMemberRef(TreePath path, Tree node) {
            if (isIgnoredRefNode(path, node)) {
                return;
            }
            var el = trees.getElement(path);
            if (el == null) {
                return;
            }
            switch (el.getKind()) {
                case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION_TYPE -> {
                    var fq = ((TypeElement) el).getQualifiedName().toString();
                    if (!fq.isEmpty()) {
                        var pos = locator.treePos(node);
                        out.references.add(new RefFact(currentDeclKey(), fq, fq, RefKind.TYPE, pos, null, false));
                        recordPackageDep(fq, pos.line());
                    }
                }
                case FIELD, ENUM_CONSTANT -> recordFieldAccess(path, node, (VariableElement) el);
                default -> {}
            }
        }

        private boolean isIgnoredRefNode(TreePath path, Tree node) {
            if (node instanceof IdentifierTree id
                    && (id.getName().contentEquals("this") || id.getName().contentEquals("super"))) {
                return true;
            }
            var parent = path.getParentPath() != null ? path.getParentPath().getLeaf() : null;
            if (parent instanceof ImportTree || parent instanceof PackageTree) {
                return true;
            }
            if (parent instanceof MethodInvocationTree mi && mi.getMethodSelect() == node) {
                return true;
            }
            if (parent instanceof MemberSelectTree ms && ms.getExpression() == node) {
                var gp = path.getParentPath().getParentPath() != null ? path.getParentPath().getParentPath().getLeaf() : null;
                if (gp instanceof MethodInvocationTree mi && mi.getMethodSelect() == ms
                        && COLLECTION_MUTATORS.contains(ms.getIdentifier().toString())
                        && AstWriteAndMockHelper.isStatementResultUnused(path.getParentPath().getParentPath())) {
                    return trees.getElement(path) instanceof VariableElement ve
                            && ve.getKind() == ElementKind.FIELD
                            && AstWriteAndMockHelper.isMutableContainerType(ve.asType(), symbols);
                }
            }
            return false;
        }

        private void recordFieldAccess(TreePath path, Tree node, VariableElement ve) {
            var key = symbols.symbolKey(ve);
            if (key == null) {
                return;
            }
            var pos = locator.treePos(node);
            var ownerFq = ve.getEnclosingElement() instanceof TypeElement te ? te.getQualifiedName().toString() : "";
            if (AstWriteAndMockHelper.isAssignmentTarget(path)) {
                var kind = AstWriteAndMockHelper.isAliasParameterAssign(path, trees, symbols)
                        ? RefKind.ALIAS_WRITE : RefKind.WRITE;
                out.references.add(new RefFact(
                        currentDeclKey(), key, ownerFq,
                        kind, pos, locator.enclosingStatementPos(path),
                        AstWriteAndMockHelper.isWriteStatementPure(path)
                ));
            } else if (AstWriteAndMockHelper.isCompoundOrUnaryWrite(path)) {
                out.references.add(new RefFact(currentDeclKey(), key, ownerFq, RefKind.WRITE, pos, locator.enclosingStatementPos(path), false));
                out.references.add(new RefFact(currentDeclKey(), key, ownerFq, RefKind.READ, pos, null, false));
            } else {
                out.references.add(new RefFact(currentDeclKey(), key, ownerFq, RefKind.READ, pos, null, false));
            }
            recordPackageDep(ownerFq, pos.line());
        }

        private void extractSuppressWarnings(ModifiersTree mods, Tree targetTree) {
            if (mods == null || mods.getAnnotations().isEmpty()) return;
            Pos covers = null;
            for (var at : mods.getAnnotations()) {
                if (!SymbolKeys.simpleTreeName(at.getAnnotationType()).equals("SuppressWarnings")) continue;
                var vals = SymbolKeys.extractAnnotationStringArgs(at);
                if (vals.isEmpty()) continue;
                if (covers == null) covers = locator.treePos(targetTree);
                var aPos = locator.treePos(at);
                var reason = DirectiveScanner.findAdjacentReason(lines, aPos.line());
                if (reason == null) reason = DirectiveScanner.findAdjacentReason(lines, covers.line());
                suppressAnnotations.add(new SuppressAnnotationFact(aPos, covers, vals, reason));
            }
        }

        private void recordPackageDep(String targetFqName, int line) {
            if (isTestUnit || fileIsGenerated || targetFqName == null || targetFqName.isEmpty() || targetFqName.indexOf('.') <= 0) return;
            var targetPkg = SymbolKeys.packageFromFqName(targetFqName);
            if (targetPkg.isEmpty() || targetPkg.equals(packageName)
                    || targetPkg.startsWith("java.") || targetPkg.startsWith("javax.") || targetPkg.startsWith("jakarta.")) {
                return;
            }
            if (recordedPkgDeps.add(targetPkg)) {
                out.packageDeps.add(new PackageDepFact(packageName, targetPkg, relPath, line));
            }
        }

        private boolean isCompletedAllOfJoin(String ownerFq, String methodName, TreePath callPath) {
            if (!ownerFq.equals("java.util.concurrent.CompletableFuture")
                    || (!methodName.equals("join") && !methodName.equals("get"))) {
                return false;
            }
            // Classic Java idiom: CompletableFuture.allOf(...).thenApply(v -> list.stream().map(CompletableFuture::join)...)
            for (var p = callPath.getParentPath(); p != null; p = p.getParentPath()) {
                if (p.getLeaf() instanceof MethodTree mt && mt.getBody() != null) {
                    var cached = methodHasAllOf.get(mt);
                    if (cached != null) {
                        return cached;
                    }
                    var found = AstWriteAndMockHelper.containsCompletableFutureAllOf(mt.getBody());
                    methodHasAllOf.put(mt, found);
                    return found;
                }
            }
            return false;
        }
    }
}

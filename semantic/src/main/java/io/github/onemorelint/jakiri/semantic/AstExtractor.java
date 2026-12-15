package io.github.onemorelint.jakiri.semantic;

import com.sun.source.tree.*;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.github.onemorelint.jakiri.semantic.Facts.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

/**
 * Walks attributed javac {@link CompilationUnitTree}s using only public {@code jdk.compiler} APIs
 * and delegates focused analyses to {@link SymbolKeys}, {@link SourceLocator},
 * {@link CatchAnalyzer}, {@link MethodBodyAnalyzer}, and {@link AsyncAndTimeAnalyzer}.
 */
final class AstExtractor {
    private static final Set<String> COLLECTION_MUTATORS = Set.of(
            "put", "putAll", "putIfAbsent", "add", "addAll", "set", "offer", "push",
            "clear", "remove", "removeAll", "retainAll", "compute", "merge", "replace",
            "lazySet", "setRelease", "setOpaque", "getAndSet", "append"
    );
    private static final Set<String> MOCK_FIELD_ANNOTATIONS = Set.of(
            "org.mockito.Mock",
            "org.mockito.Spy",
            "org.springframework.boot.test.mock.mockito.MockBean",
            "org.springframework.test.context.bean.override.mockito.MockitoBean"
    );
    private static final Set<String> CONFIG_ANNOTATIONS = Set.of(
            "org.springframework.boot.context.properties.ConfigurationProperties",
            "io.micronaut.context.annotation.ConfigurationProperties",
            "io.smallrye.config.ConfigMapping",
            "io.quarkus.runtime.annotations.ConfigRoot",
            "org.eclipse.microprofile.config.inject.ConfigProperties"
    );

    private final Trees trees;
    private final SourcePositions positions;
    private final SymbolKeys symbols;
    private final CatchAnalyzer catchAnalyzer;
    private final MethodBodyAnalyzer bodyAnalyzer;
    private final AsyncAndTimeAnalyzer asyncTimeAnalyzer;

    AstExtractor(Trees trees, Elements elements, Types types) {
        this.trees = trees;
        this.positions = trees.getSourcePositions();
        this.symbols = new SymbolKeys(elements, types);
        this.catchAnalyzer = new CatchAnalyzer(trees, symbols);
        this.bodyAnalyzer = new MethodBodyAnalyzer(trees, symbols);
        this.asyncTimeAnalyzer = new AsyncAndTimeAnalyzer(symbols);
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
        final Set<String> jpmsExportedPackages = new TreeSet<>();
        final Set<String> jpmsServiceProviders = new TreeSet<>();
        final Set<String> configClassFqNames = new TreeSet<>();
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
        var lines = sourceText.split("\n", -1);
        var generated = fileIsGenerated || scan.isGenerated();
        var pkg = cu.getPackageName() != null ? cu.getPackageName().toString() : "";

        if (cu.getModule() != null) {
            out.hasModuleInfo = true;
            extractModuleInfo(cu.getModule(), out);
        }

        var imports = new ArrayList<ImportFact>();
        for (var imp : cu.getImports()) {
            var qn = imp.getQualifiedIdentifier().toString();
            imports.add(new ImportFact(qn, imp.isStatic(), qn.endsWith(".*"), locator.treePos(imp)));
        }

        var suppressAnnotations = new ArrayList<SuppressAnnotationFact>();
        new FileWalker(relPath, lines, locator, pkg, isTestUnit, generated, suppressAnnotations, out)
                .scan(new TreePath(cu), null);

        out.files.add(new FileFact(
                relPath, pkg, scan.codeLines(), generated,
                isTestUnit || isTestPath(relPath), imports, scan.directives(), suppressAnnotations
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
        private final Set<String> recordedPkgDeps = new TreeSet<>();
        private int blockingSchedulerDepth;
        private int virtualThreadDepth;

        FileWalker(
                String relPath,
                String[] lines,
                SourceLocator locator,
                String packageName,
                boolean isTestUnit,
                boolean fileIsGenerated,
                List<SuppressAnnotationFact> suppressAnnotations,
                Collector out
        ) {
            this.relPath = relPath;
            this.lines = lines;
            this.locator = locator;
            this.packageName = packageName;
            this.isTestUnit = isTestUnit;
            this.fileIsGenerated = fileIsGenerated;
            this.suppressAnnotations = suppressAnnotations;
            this.out = out;
        }

        private String currentDeclKey() {
            return declKeyStack.peek();
        }

        @Override
        public Void visitClass(ClassTree node, Void p) {
            var el = trees.getElement(getCurrentPath());
            if (!(el instanceof TypeElement te)) return super.visitClass(node, p);
            var key = symbols.symbolKey(te);
            var fqName = te.getQualifiedName().toString();
            if (fqName.isEmpty()) {
                var pos = locator.treePos(node);
                for (var s : symbols.directSupertypesOf(te)) {
                    out.references.add(new RefFact(relPath, currentDeclKey(), s, s, SymbolKeys.simpleName(s), RefKind.ANONYMOUS_IMPL, pos, null, false));
                    recordPackageDep(s, pos.line());
                }
                return super.visitClass(node, p);
            }

            var kind = switch (te.getKind()) {
                case INTERFACE -> DeclKind.INTERFACE;
                case ENUM -> DeclKind.ENUM;
                case RECORD -> DeclKind.RECORD;
                case ANNOTATION_TYPE -> DeclKind.ANNOTATION;
                default -> DeclKind.CLASS;
            };
            var annos = symbols.extractAnnotations(node.getModifiers(), te, locator);
            extractSuppressWarnings(node.getModifiers(), node, typeStack.isEmpty());

            var synthetic = locator.startOffset(node) < 0 || SymbolKeys.hasAnnotation(annos, "lombok.Generated");
            var generated = fileIsGenerated || SymbolKeys.hasGeneratedAnnotation(annos);
            var isConfig = isConfigType(te, annos);
            if (isConfig) out.configClassFqNames.add(fqName);

            var ownerKey = typeStack.isEmpty() ? null : symbols.symbolKey(typeStack.peek());
            var ownerFqName = typeStack.isEmpty() ? null : typeStack.peek().getQualifiedName().toString();
            var declPos = locator.treePos(node);
            var nPos = locator.namePos(node, te.getSimpleName().toString());
            var supers = symbols.directSupertypesOf(te);
            for (var s : supers) {
                out.references.add(new RefFact(relPath, key, s, s, SymbolKeys.simpleName(s), RefKind.SUPER, nPos, null, false));
                recordPackageDep(s, nPos.line());
            }

            out.declarations.add(new DeclFact(
                    key, kind, te.getSimpleName().toString(), fqName, ownerKey, ownerFqName, packageName,
                    nPos, declPos, SymbolKeys.visibilityOf(te.getModifiers()),
                    te.getModifiers().contains(Modifier.STATIC),
                    te.getModifiers().contains(Modifier.ABSTRACT) || kind == DeclKind.INTERFACE,
                    te.getModifiers().contains(Modifier.FINAL) || kind == DeclKind.RECORD || kind == DeclKind.ENUM,
                    false, false, synthetic, generated, false, annos, supers, List.of(),
                    null, List.of(), null, true, isConfig, null
            ));

            if (kind == DeclKind.RECORD) {
                for (var rc : te.getRecordComponents()) {
                    out.declarations.add(new DeclFact(
                            symbols.symbolKey(rc), DeclKind.RECORD_COMPONENT, rc.getSimpleName().toString(),
                            fqName + "." + rc.getSimpleName(), key, fqName, packageName, nPos, declPos,
                            Visibility.PRIVATE, false, false, true, false, false, false, generated, false,
                            List.of(), List.of(), List.of(), null, List.of(),
                            symbols.toTypeFact(rc.asType(), null, locator), true, false, null
                    ));
                }
            }

            declKeyStack.push(key);
            typeStack.push(te);
            try {
                return super.visitClass(node, p);
            } finally {
                typeStack.pop();
                declKeyStack.pop();
            }
        }

        @Override
        public Void visitMethod(MethodTree node, Void p) {
            var el = trees.getElement(getCurrentPath());
            if (!(el instanceof ExecutableElement ee) || !(ee.getEnclosingElement() instanceof TypeElement owner)) {
                return super.visitMethod(node, p);
            }
            var ownerFq = owner.getQualifiedName().toString();
            if (ownerFq.isEmpty()) return super.visitMethod(node, p);

            var key = symbols.symbolKey(ee);
            var ownerKey = symbols.symbolKey(owner);
            var isCtor = ee.getKind() == ElementKind.CONSTRUCTOR;
            var displayName = isCtor ? owner.getSimpleName().toString() : ee.getSimpleName().toString();
            var annos = symbols.extractAnnotations(node.getModifiers(), ee, locator);
            extractSuppressWarnings(node.getModifiers(), node, false);

            var synthetic = isSyntheticMethod(node, ee, displayName, annos);
            var generated = fileIsGenerated || SymbolKeys.hasGeneratedAnnotation(annos);
            var overridden = symbols.collectOverriddenKeys(ee);
            var isOverride = !overridden.isEmpty() || SymbolKeys.hasAnnotation(annos, "java.lang.Override");

            var declPos = locator.treePos(node);
            var nPos = locator.namePos(node, displayName);
            var retType = isCtor ? null : symbols.toTypeFact(ee.getReturnType(), node.getModifiers(), locator);

            var params = new ArrayList<ParamFact>();
            var paramTrees = node.getParameters();
            var paramEls = ee.getParameters();
            for (var i = 0; i < paramTrees.size() && i < paramEls.size(); i++) {
                var pt = paramTrees.get(i);
                var pe = paramEls.get(i);
                params.add(new ParamFact(
                        pe.getSimpleName().toString(), i,
                        symbols.toTypeFact(pe.asType(), pt.getModifiers(), locator),
                        locator.treePos(pt)
                ));
            }

            var isRecordAccessor = owner.getKind() == ElementKind.RECORD && !isCtor && params.isEmpty()
                    && owner.getRecordComponents().stream().anyMatch(rc -> rc.getSimpleName().equals(ee.getSimpleName()));
            var bodyFact = bodyAnalyzer.analyzeBody(
                    node, getCurrentPath(), ee, owner, annos, isCtor, isOverride,
                    isRecordAccessor, isTestUnit, declPos, locator
            );

            out.declarations.add(new DeclFact(
                    key, isCtor ? DeclKind.CONSTRUCTOR : DeclKind.METHOD, displayName,
                    ownerFq + "." + displayName, ownerKey, ownerFq, packageName, nPos, declPos,
                    SymbolKeys.visibilityOf(ee.getModifiers()),
                    ee.getModifiers().contains(Modifier.STATIC),
                    ee.getModifiers().contains(Modifier.ABSTRACT),
                    ee.getModifiers().contains(Modifier.FINAL),
                    ee.getModifiers().contains(Modifier.NATIVE),
                    ee.getModifiers().contains(Modifier.SYNCHRONIZED),
                    synthetic || isRecordAccessor, generated, isOverride, annos, List.of(), overridden,
                    retType, params, null, true, false, bodyFact
            ));

            var methodAsync = asyncTimeAnalyzer.detectMethodAsyncContext(ee, overridden);
            declKeyStack.push(key);
            if (methodAsync != null) asyncStack.push(methodAsync);
            try {
                return super.visitMethod(node, p);
            } finally {
                if (methodAsync != null) asyncStack.pop();
                declKeyStack.pop();
            }
        }

        @Override
        public Void visitVariable(VariableTree node, Void p) {
            var el = trees.getElement(getCurrentPath());
            if (el instanceof VariableElement ve
                    && (ve.getKind() == ElementKind.FIELD || ve.getKind() == ElementKind.ENUM_CONSTANT)
                    && ve.getEnclosingElement() instanceof TypeElement owner
                    && !owner.getQualifiedName().toString().isEmpty()) {
                var ownerFq = owner.getQualifiedName().toString();
                var key = symbols.symbolKey(ve);
                var annos = symbols.extractAnnotations(node.getModifiers(), ve, locator);
                extractSuppressWarnings(node.getModifiers(), node, false);

                if (SymbolKeys.hasAnyAnnotation(annos, MOCK_FIELD_ANNOTATIONS)) {
                    var mocked = symbols.erasedTypeName(ve.asType());
                    if (!mocked.isEmpty()) {
                        out.calls.add(new CallFact(relPath, currentDeclKey(), null, locator.treePos(node), List.of(), mocked, null));
                    }
                }
                if (SymbolKeys.hasAnnotation(annos, "org.springframework.beans.factory.annotation.Value")
                        || SymbolKeys.hasAnnotation(annos, "io.micronaut.context.annotation.Value")
                        || SymbolKeys.hasAnnotation(annos, "org.eclipse.microprofile.config.inject.ConfigProperty")) {
                    out.configClassFqNames.add(ownerFq);
                }

                var synthetic = locator.startOffset(node) < 0 || SymbolKeys.hasAnnotation(annos, "lombok.Generated");
                var generated = fileIsGenerated || SymbolKeys.hasGeneratedAnnotation(annos);
                var initPure = node.getInitializer() == null || SourceLocator.isPureExpr(node.getInitializer());

                out.declarations.add(new DeclFact(
                        key, ve.getKind() == ElementKind.ENUM_CONSTANT ? DeclKind.ENUM_CONSTANT : DeclKind.FIELD,
                        ve.getSimpleName().toString(), ownerFq + "." + ve.getSimpleName(),
                        symbols.symbolKey(owner), ownerFq, packageName,
                        locator.namePos(node, ve.getSimpleName().toString()), locator.treePos(node),
                        SymbolKeys.visibilityOf(ve.getModifiers()),
                        ve.getModifiers().contains(Modifier.STATIC), false,
                        ve.getModifiers().contains(Modifier.FINAL), false, false,
                        synthetic, generated, false, annos, List.of(), List.of(), null, List.of(),
                        symbols.toTypeFact(ve.asType(), node.getModifiers(), locator), initPure, false, null
                ));

                declKeyStack.push(key);
                try {
                    return super.visitVariable(node, p);
                } finally {
                    declKeyStack.pop();
                }
            }
            return super.visitVariable(node, p);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
            var target = trees.getElement(getCurrentPath());
            var pos = locator.treePos(node);
            var ownerFq = "";
            var methodName = "";

            if (target instanceof ExecutableElement ee) {
                var targetKey = symbols.symbolKey(ee);
                if (ee.getEnclosingElement() instanceof TypeElement te) {
                    ownerFq = te.getQualifiedName().toString();
                }
                methodName = ee.getSimpleName().toString();
                if (targetKey != null) {
                    out.references.add(new RefFact(relPath, currentDeclKey(), targetKey, ownerFq, methodName, RefKind.CALL, pos, null, false));
                    recordPackageDep(ownerFq, pos.line());
                }

                if (node.getMethodSelect() instanceof MemberSelectTree ms
                        && COLLECTION_MUTATORS.contains(methodName)
                        && isStatementResultUnused(getCurrentPath())) {
                    var recvPath = TreePath.getPath(getCurrentPath(), ms.getExpression());
                    if (recvPath != null && trees.getElement(recvPath) instanceof VariableElement ve
                            && ve.getKind() == ElementKind.FIELD) {
                        var fk = symbols.symbolKey(ve);
                        if (fk != null) {
                            out.references.add(new RefFact(
                                    relPath, currentDeclKey(), fk,
                                    ve.getEnclosingElement() instanceof TypeElement te ? te.getQualifiedName().toString() : "",
                                    ve.getSimpleName().toString(), RefKind.MUTATE_COLLECTION, pos,
                                    locator.enclosingStatementPos(getCurrentPath()),
                                    SourceLocator.areAllArgsPure(node.getArguments())
                            ));
                        }
                    }
                }

                var argNulls = new ArrayList<ArgNullability>(node.getArguments().size());
                for (var arg : node.getArguments()) {
                    argNulls.add(bodyAnalyzer.classifyArgNullability(arg, new TreePath(getCurrentPath(), arg)));
                }
                var mockedType = detectMockedType(ownerFq, methodName, node.getArguments());
                var reflectiveClass = detectReflectiveClassLiteral(ownerFq, methodName, node.getArguments());
                if (reflectiveClass != null) out.stringLiteralFqNames.add(reflectiveClass);
                out.calls.add(new CallFact(relPath, currentDeclKey(), targetKey, pos, argNulls, mockedType, reflectiveClass));

                var tc = asyncTimeAnalyzer.detectTimeCall(relPath, currentDeclKey(), ownerFq, methodName, node, getCurrentPath(), pos);
                if (tc != null) out.timeCalls.add(tc);
                if (!asyncStack.isEmpty() && asyncTimeAnalyzer.isBlockingCall(ownerFq, methodName, ee)
                        && !isCompletedAllOfJoin(ownerFq, methodName, getCurrentPath())) {
                    out.blockingCalls.add(new BlockingCallFact(
                            relPath, currentDeclKey(), pos, ownerFq + "." + methodName,
                            asyncStack.peek(), blockingSchedulerDepth > 0, virtualThreadDepth > 0
                    ));
                }
            }

            var lambdaAsync = asyncTimeAnalyzer.detectInvocationAsyncContext(ownerFq, methodName, node);
            var entersBlocking = asyncTimeAnalyzer.isBlockingSchedulerSwitch(methodName, node);
            var entersVirtual = asyncTimeAnalyzer.isVirtualThreadInvocation(ownerFq, methodName);
            if (lambdaAsync != null) asyncStack.push(lambdaAsync);
            if (entersBlocking) blockingSchedulerDepth++;
            if (entersVirtual) virtualThreadDepth++;
            try {
                return super.visitMethodInvocation(node, p);
            } finally {
                if (entersVirtual) virtualThreadDepth--;
                if (entersBlocking) blockingSchedulerDepth--;
                if (lambdaAsync != null) asyncStack.pop();
            }
        }

        @Override
        public Void visitNewClass(NewClassTree node, Void p) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                var pos = locator.treePos(node);
                var targetKey = symbols.symbolKey(ee);
                var ownerFq = ee.getEnclosingElement() instanceof TypeElement te ? te.getQualifiedName().toString() : "";
                if (targetKey != null) {
                    out.references.add(new RefFact(relPath, currentDeclKey(), targetKey, ownerFq, "<init>", RefKind.NEW, pos, null, false));
                    if (!ownerFq.isEmpty()) {
                        out.references.add(new RefFact(relPath, currentDeclKey(), ownerFq, ownerFq, SymbolKeys.simpleName(ownerFq), RefKind.TYPE, pos, null, false));
                        recordPackageDep(ownerFq, pos.line());
                    }
                    var argNulls = new ArrayList<ArgNullability>(node.getArguments().size());
                    for (var arg : node.getArguments()) {
                        argNulls.add(bodyAnalyzer.classifyArgNullability(arg, new TreePath(getCurrentPath(), arg)));
                    }
                    out.calls.add(new CallFact(relPath, currentDeclKey(), targetKey, pos, argNulls, null, null));
                }
            }
            return super.visitNewClass(node, p);
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
            var tm = trees.getTypeMirror(getCurrentPath());
            if (tm instanceof DeclaredType dt && dt.asElement() instanceof TypeElement te) {
                var fq = te.getQualifiedName().toString();
                if (!fq.isEmpty()) {
                    var pos = locator.treePos(node);
                    out.references.add(new RefFact(relPath, currentDeclKey(), fq, fq, te.getSimpleName().toString(), RefKind.ANONYMOUS_IMPL, pos, null, false));
                }
            }
            return super.visitLambdaExpression(node, p);
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree node, Void p) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                var pos = locator.treePos(node);
                var targetKey = symbols.symbolKey(ee);
                var ownerFq = ee.getEnclosingElement() instanceof TypeElement te ? te.getQualifiedName().toString() : "";
                if (targetKey != null) {
                    out.references.add(new RefFact(relPath, currentDeclKey(), targetKey, ownerFq, ee.getSimpleName().toString(), RefKind.METHOD_REF, pos, null, false));
                    recordPackageDep(ownerFq, pos.line());
                }
                if (!asyncStack.isEmpty() && asyncTimeAnalyzer.isBlockingCall(ownerFq, ee.getSimpleName().toString(), ee)
                        && !isCompletedAllOfJoin(ownerFq, ee.getSimpleName().toString(), getCurrentPath())) {
                    out.blockingCalls.add(new BlockingCallFact(
                            relPath, currentDeclKey(), pos, ownerFq + "." + ee.getSimpleName(),
                            asyncStack.peek(), blockingSchedulerDepth > 0, virtualThreadDepth > 0
                    ));
                }
            }
            return super.visitMemberReference(node, p);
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
                    out.references.add(new RefFact(relPath, currentDeclKey(), fq, fq, te.getSimpleName().toString(), RefKind.CLASS_LITERAL, pos, null, false));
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
                out.references.add(new RefFact(relPath, currentDeclKey(), fq, fq, te.getSimpleName().toString(), RefKind.ANNOTATION, pos, null, false));
                recordPackageDep(fq, pos.line());
            }
            return super.visitAnnotation(node, p);
        }

        @Override
        public Void visitLiteral(LiteralTree node, Void p) {
            if (node.getKind() == Tree.Kind.STRING_LITERAL && node.getValue() instanceof String s) {
                ExternalScanner.extractFqNamesFromLiteral(s, out.stringLiteralFqNames);
            }
            return super.visitLiteral(node, p);
        }

        @Override
        public Void visitThrow(ThrowTree node, Void p) {
            if (!isTestUnit) {
                var tf = catchAnalyzer.extractThrowFact(node, getCurrentPath(), relPath, currentDeclKey(), locator);
                if (tf != null) out.throwSites.add(tf);
            }
            return super.visitThrow(node, p);
        }

        @Override
        public Void visitTry(TryTree node, Void p) {
            if (!isTestUnit) {
                out.messageMatches.addAll(
                        catchAnalyzer.analyzeTryMessageMatches(node, getCurrentPath(), relPath, currentDeclKey(), locator)
                );
            }
            return super.visitTry(node, p);
        }

        @Override
        public Void visitCatch(CatchTree node, Void p) {
            var cf = catchAnalyzer.analyze(node, getCurrentPath(), relPath, currentDeclKey(), locator);
            if (cf != null) out.catches.add(cf);
            return super.visitCatch(node, p);
        }

        private void recordIdentifierOrMemberRef(TreePath path, Tree node) {
            var parent = path.getParentPath() != null ? path.getParentPath().getLeaf() : null;
            if (parent instanceof ImportTree || parent instanceof PackageTree) return;
            if (parent instanceof MethodInvocationTree mi && mi.getMethodSelect() == node) return;
            if (parent instanceof MemberSelectTree ms && ms.getExpression() == node) {
                var gp = path.getParentPath().getParentPath() != null ? path.getParentPath().getParentPath().getLeaf() : null;
                if (gp instanceof MethodInvocationTree mi && mi.getMethodSelect() == ms
                        && COLLECTION_MUTATORS.contains(ms.getIdentifier().toString())
                        && isStatementResultUnused(path.getParentPath().getParentPath())) {
                    return;
                }
            }
            var el = trees.getElement(path);
            if (el == null) return;
            var pos = locator.treePos(node);
            switch (el.getKind()) {
                case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION_TYPE -> {
                    var te = (TypeElement) el;
                    var fq = te.getQualifiedName().toString();
                    if (!fq.isEmpty()) {
                        out.references.add(new RefFact(relPath, currentDeclKey(), fq, fq, te.getSimpleName().toString(), RefKind.TYPE, pos, null, false));
                        recordPackageDep(fq, pos.line());
                    }
                }
                case FIELD, ENUM_CONSTANT -> {
                    var ve = (VariableElement) el;
                    var key = symbols.symbolKey(ve);
                    var ownerFq = ve.getEnclosingElement() instanceof TypeElement te ? te.getQualifiedName().toString() : "";
                    if (key == null) return;
                    var isWrite = isAssignmentTarget(path);
                    var isCompound = isCompoundOrUnaryWrite(path);
                    if (isWrite && !isCompound) {
                        var kind = isAliasParameterAssign(path) ? RefKind.ALIAS_WRITE : RefKind.WRITE;
                        out.references.add(new RefFact(
                                relPath, currentDeclKey(), key, ownerFq, ve.getSimpleName().toString(),
                                kind, pos, locator.enclosingStatementPos(path), isWriteStatementPure(path)
                        ));
                    } else if (isCompound) {
                        out.references.add(new RefFact(relPath, currentDeclKey(), key, ownerFq, ve.getSimpleName().toString(), RefKind.WRITE, pos, locator.enclosingStatementPos(path), false));
                        out.references.add(new RefFact(relPath, currentDeclKey(), key, ownerFq, ve.getSimpleName().toString(), RefKind.READ, pos, null, false));
                    } else {
                        out.references.add(new RefFact(relPath, currentDeclKey(), key, ownerFq, ve.getSimpleName().toString(), RefKind.READ, pos, null, false));
                    }
                    recordPackageDep(ownerFq, pos.line());
                }
                default -> {}
            }
        }

        private boolean isSyntheticMethod(MethodTree node, ExecutableElement ee, String displayName, List<AnnotationFact> annos) {
            if (!symbols.isExplicit(ee)) return true;
            var start = locator.startOffset(node);
            if (start < 0 || SymbolKeys.hasAnnotation(annos, "lombok.Generated")) return true;
            var end = locator.endOffset(node);
            if (ee.getKind() == ElementKind.METHOD && end >= start) {
                return locator.findIdentifierInHeader((int) start, (int) Math.min(end, start + 400), displayName) < 0;
            }
            return false;
        }

        private void extractSuppressWarnings(ModifiersTree mods, Tree targetTree, boolean topType) {
            if (mods == null) return;
            var covers = locator.treePos(targetTree);
            for (var at : mods.getAnnotations()) {
                if (!SymbolKeys.simpleName(at.getAnnotationType().toString()).equals("SuppressWarnings")) continue;
                var vals = SymbolKeys.extractAnnotationStringArgs(at);
                if (vals.isEmpty()) continue;
                var aPos = locator.treePos(at);
                var reason = DirectiveScanner.findAdjacentReason(lines, aPos.line());
                if (reason == null) reason = DirectiveScanner.findAdjacentReason(lines, covers.line());
                suppressAnnotations.add(new SuppressAnnotationFact(aPos, covers, vals, reason, topType));
            }
        }

        private boolean isConfigType(TypeElement te, List<AnnotationFact> annos) {
            if (SymbolKeys.hasAnyAnnotation(annos, CONFIG_ANNOTATIONS)) return true;
            var name = te.getSimpleName().toString();
            return (name.endsWith("Properties") || name.endsWith("Config") || name.endsWith("Settings"))
                    && SymbolKeys.hasAnnotation(annos, "org.springframework.stereotype.Component");
        }

        private void recordPackageDep(String targetFqName, int line) {
            if (isTestUnit || targetFqName == null || targetFqName.isEmpty() || targetFqName.indexOf('.') <= 0) return;
            var targetPkg = SymbolKeys.packageFromFqName(targetFqName);
            if (targetPkg.isEmpty() || targetPkg.equals(packageName)
                    || targetPkg.startsWith("java.") || targetPkg.startsWith("javax.") || targetPkg.startsWith("jakarta.")) {
                return;
            }
            if (recordedPkgDeps.add(packageName + "->" + targetPkg)) {
                out.packageDeps.add(new PackageDepFact(packageName, targetPkg, relPath, line));
            }
        }

        private String detectMockedType(String ownerFq, String methodName, List<? extends ExpressionTree> args) {
            if ((ownerFq.equals("org.mockito.Mockito") || ownerFq.equals("org.easymock.EasyMock"))
                    && (methodName.equals("mock") || methodName.equals("spy") || methodName.equals("createMock"))
                    && !args.isEmpty() && args.get(0) instanceof MemberSelectTree ms
                    && ms.getIdentifier().contentEquals("class")) {
                var argPath = TreePath.getPath(getCurrentPath(), ms.getExpression());
                if (argPath != null) return symbols.erasedTypeName(trees.getTypeMirror(argPath));
            }
            if (ownerFq.equals("java.lang.reflect.Proxy") && methodName.equals("newProxyInstance") && args.size() >= 2) {
                var found = new ArrayList<String>();
                new TreePathScanner<Void, Void>() {
                    @Override
                    public Void visitMemberSelect(MemberSelectTree node, Void p) {
                        if (node.getIdentifier().contentEquals("class")) {
                            var n = symbols.erasedTypeName(trees.getTypeMirror(new TreePath(getCurrentPath(), node.getExpression())));
                            if (!n.isEmpty()) found.add(n);
                        }
                        return super.visitMemberSelect(node, p);
                    }
                }.scan(TreePath.getPath(getCurrentPath(), args.get(1)), null);
                return found.isEmpty() ? null : found.get(0);
            }
            return null;
        }

        private static String detectReflectiveClassLiteral(String ownerFq, String methodName, List<? extends ExpressionTree> args) {
            if (ownerFq.equals("java.lang.Class") && methodName.equals("forName")
                    && !args.isEmpty() && args.get(0) instanceof LiteralTree lt && lt.getValue() instanceof String s) {
                return s;
            }
            return null;
        }

        private static boolean isCompletedAllOfJoin(String ownerFq, String methodName, TreePath callPath) {
            if (!ownerFq.equals("java.util.concurrent.CompletableFuture")
                    || (!methodName.equals("join") && !methodName.equals("get"))) {
                return false;
            }
            // Classic Java idiom: CompletableFuture.allOf(...).thenApply(v -> list.stream().map(CompletableFuture::join)...)
            for (var p = callPath.getParentPath(); p != null; p = p.getParentPath()) {
                if (p.getLeaf() instanceof MethodTree mt && mt.getBody() != null) {
                    return mt.getBody().toString().contains("CompletableFuture.allOf(");
                }
            }
            return false;
        }

        private boolean isAliasParameterAssign(TreePath lhsPath) {
            var parent = lhsPath.getParentPath();
            if (parent == null || !(parent.getLeaf() instanceof AssignmentTree at)) return false;
            var rhsEl = trees.getElement(new TreePath(parent, at.getExpression()));
            if (!(rhsEl instanceof VariableElement ve) || ve.getKind() != ElementKind.PARAMETER) return false;
            var tm = ve.asType();
            return !tm.getKind().isPrimitive() && !symbols.erasedTypeName(tm).equals("java.lang.String");
        }

        private static boolean isStatementResultUnused(TreePath path) {
            return path != null && path.getParentPath() != null
                    && path.getParentPath().getLeaf() instanceof ExpressionStatementTree;
        }

        private static boolean isAssignmentTarget(TreePath path) {
            var parent = path.getParentPath();
            return parent != null && parent.getLeaf() instanceof AssignmentTree at && at.getVariable() == path.getLeaf();
        }

        private static boolean isCompoundOrUnaryWrite(TreePath path) {
            var parent = path.getParentPath();
            if (parent == null) return false;
            var leaf = parent.getLeaf();
            if (leaf instanceof CompoundAssignmentTree cat && cat.getVariable() == path.getLeaf()) return true;
            if (leaf instanceof UnaryTree ut && ut.getExpression() == path.getLeaf()) {
                return switch (ut.getKind()) {
                    case POSTFIX_INCREMENT, POSTFIX_DECREMENT, PREFIX_INCREMENT, PREFIX_DECREMENT -> true;
                    default -> false;
                };
            }
            return false;
        }

        private static boolean isWriteStatementPure(TreePath lhsPath) {
            var parent = lhsPath.getParentPath();
            if (parent == null || !(parent.getLeaf() instanceof AssignmentTree at)) return false;
            return parent.getParentPath() != null
                    && parent.getParentPath().getLeaf() instanceof ExpressionStatementTree
                    && SourceLocator.isPureExpr(at.getExpression());
        }
    }
}

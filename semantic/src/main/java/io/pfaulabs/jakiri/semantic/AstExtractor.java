// jakiri-ignore-file[wide-directory]: the extraction helpers share package-private access to javac trees and symbols
package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.DeconstructionPatternTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.deslop.jvm.model.SemanticModels;
import io.pfaulabs.deslop.jvm.scan.ExternalResourceScanner;
import io.pfaulabs.jakiri.semantic.AsyncBlockingAnalyzer.AsyncWalkState;
import io.pfaulabs.jakiri.semantic.Facts.BlockingCallFact;
import io.pfaulabs.jakiri.semantic.Facts.BoundMethodArg;
import io.pfaulabs.jakiri.semantic.Facts.CallFact;
import io.pfaulabs.jakiri.semantic.Facts.CatchFact;
import io.pfaulabs.jakiri.semantic.Facts.ClassStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.FileFact;
import io.pfaulabs.jakiri.semantic.Facts.MessageMatchFact;
import io.pfaulabs.jakiri.semantic.Facts.PackageDepFact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.SuppressAnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.ThrowFact;
import io.pfaulabs.jakiri.semantic.Facts.TimeCallFact;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import io.pfaulabs.jakiri.semantic.MethodBodyAnalyzer.MethodContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Walks attributed javac [CompilationUnitTree]s using only public `jdk.compiler` APIs
/// and delegates focused analyses to [SymbolKeys], [SourceLocator],
/// [CatchAnalyzer], [MethodBodyAnalyzer], [TimeCallAnalyzer],
/// [AsyncBlockingAnalyzer], [ClassBoilerplateAnalyzer], and [CallAndWriteClassifier].
final class AstExtractor {
    private final Trees trees;
    private final SourcePositions positions;
    private final SymbolKeys symbols;
    private final CatchAnalyzer catchAnalyzer;
    private final ExceptionMessageMatchAnalyzer messageMatchAnalyzer;
    private final MethodBodyAnalyzer bodyAnalyzer;
    private final TimeCallAnalyzer timeAnalyzer;
    private final AsyncBlockingAnalyzer asyncAnalyzer;
    private final ClassBoilerplateAnalyzer boilerplateAnalyzer;
    private final ConstantFlowAnalyzer constantFlow;
    private final TypeUseClassifier typeUses;
    private final WholeValueAnalyzer wholeValues;
    private final @Nullable TypeMirror objectType;

    AstExtractor(
            Trees trees,
            Elements elements,
            Types types,
            SemanticModels semanticModels,
            Function<TypeElement, @Nullable String> externalOriginResolver) {
        this.trees = trees;
        this.positions = trees.getSourcePositions();
        this.symbols = new SymbolKeys(trees, elements, types);
        this.catchAnalyzer = new CatchAnalyzer(trees, symbols);
        this.messageMatchAnalyzer = new ExceptionMessageMatchAnalyzer(trees, symbols);
        this.bodyAnalyzer = new MethodBodyAnalyzer(trees, symbols, externalOriginResolver);
        this.timeAnalyzer = new TimeCallAnalyzer(semanticModels);
        this.asyncAnalyzer = new AsyncBlockingAnalyzer(trees, symbols, semanticModels);
        this.boilerplateAnalyzer = new ClassBoilerplateAnalyzer(trees, types, symbols);
        this.constantFlow = new ConstantFlowAnalyzer(trees, symbols);
        this.typeUses = new TypeUseClassifier(trees, symbols);
        this.wholeValues = new WholeValueAnalyzer(trees, symbols);
        var object = elements.getTypeElement("java.lang.Object");
        this.objectType = object == null ? null : object.asType();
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
        final Map<String, Set<String>> stringLiteralsByFile = new TreeMap<>();
        boolean hasModuleInfo;
    }

    void extractFile(
            CompilationUnitTree cu,
            String relPath,
            String sourceText,
            boolean isTestUnit,
            boolean fileIsGenerated,
            Collector out) {
        var scan = DirectiveScanner.scan(relPath, sourceText);
        var locator = new SourceLocator(cu, positions, relPath, sourceText, scan.lineTable());
        var generated = fileIsGenerated || scan.isGenerated();
        var pkg = cu.getPackageName() != null ? cu.getPackageName().toString() : "";

        if (cu.getModule() != null) {
            out.hasModuleInfo = true;
            ModuleInfoReader.read(cu.getModule(), out);
        }

        var suppressAnnotations = new ArrayList<SuppressAnnotationFact>();
        var fileLiterals = new TreeSet<String>();
        AstTrees.scan(
                new FileWalker(
                        relPath,
                        scan.lines(),
                        locator,
                        pkg,
                        isTestUnit,
                        generated,
                        suppressAnnotations,
                        fileLiterals,
                        out),
                new TreePath(cu));
        if (!fileLiterals.isEmpty()) out.stringLiteralsByFile.put(relPath, fileLiterals);

        out.files.add(new FileFact(
                relPath,
                pkg,
                scan.codeLines(),
                generated,
                isTestUnit || UnitSourceLoader.isTestPath(relPath),
                scan.directives(),
                suppressAnnotations,
                scan.lineTable().starts()));
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private final class FileWalker extends TreePathScanner<Void, Void> {
        private final String relPath;
        private final List<String> lines;
        private final SourceLocator locator;
        private final String packageName;
        private final boolean isTestUnit;
        private final boolean fileIsGenerated;
        private final List<SuppressAnnotationFact> suppressAnnotations;
        private final Set<String> fileLiterals;
        private final Collector out;

        private final Deque<String> declKeyStack = new ArrayDeque<>();
        private final Deque<TypeElement> typeStack = new ArrayDeque<>();
        private final AsyncWalkState asyncState = asyncAnalyzer.newWalkState();
        private final Set<String> recordedPkgDeps = new HashSet<>();
        private final Set<String> emittedRecordComponents = new HashSet<>();
        private int syntheticMethodDepth;
        private @Nullable ExecutableElement currentMethod;
        private Set<Element> reassignedParams = Set.of();

        private @Nullable String currentDeclKey() {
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

            var kind = SymbolKeys.declKindOf(te);
            var annos = symbols.extractAnnotations(node.getModifiers(), te, getCurrentPath());
            var synthetic = locator.startOffset(node) < 0 || SymbolKeys.hasAnnotation(annos, "lombok.Generated");
            var generated = fileIsGenerated || SymbolKeys.hasGeneratedAnnotation(annos);
            if (!synthetic && !generated) {
                suppressAnnotations.addAll(
                        DirectiveScanner.suppressWarnings(node.getModifiers(), node, locator, lines));
            }

            var declPos = locator.treePos(node);
            var nPos = locator.namePos(node, te.getSimpleName().toString());
            var supers = symbols.directSupertypesOf(te);
            for (var s : supers) {
                out.references.add(new RefFact(fqName, s, s, RefKind.SUPER, nPos, null, false));
                recordPackageDep(s, nPos.line());
            }
            for (var inherited : symbols.collectInheritedInterfaceOverrides(te)) {
                out.references.add(new RefFact(
                        inherited.fromDeclKey(),
                        inherited.targetKey(),
                        inherited.targetOwnerFq(),
                        RefKind.INHERITED_OVERRIDE,
                        declPos,
                        null,
                        false));
            }

            var ownerType = typeStack.peek();
            var ownerFqName =
                    ownerType == null ? null : ownerType.getQualifiedName().toString();
            out.declarations.add(DeclFact.builder()
                    .key(fqName)
                    .kind(kind)
                    .name(te.getSimpleName().toString())
                    .fqName(fqName)
                    .ownerKey(ownerFqName)
                    .ownerFqName(ownerFqName)
                    .packageName(packageName)
                    .pos(nPos)
                    .declPos(declPos)
                    .visibility(SymbolKeys.visibilityOf(te.getModifiers()))
                    .isStatic(te.getModifiers().contains(Modifier.STATIC))
                    .isAbstract(te.getModifiers().contains(Modifier.ABSTRACT) || kind == DeclKind.INTERFACE)
                    .isFinal(te.getModifiers().contains(Modifier.FINAL)
                            || kind == DeclKind.RECORD
                            || kind == DeclKind.ENUM)
                    .isSealed(te.getModifiers().contains(Modifier.SEALED))
                    .isSynthetic(synthetic)
                    .isGenerated(generated)
                    .annotations(annos)
                    .supertypes(supers)
                    .indirectSupertypes(symbols.indirectSupertypesOf(te))
                    .initializerPure(true)
                    .isDocumentedTestSeam(DirectiveScanner.isDocumentedTestSeam(lines, declPos))
                    .build());
            if (kind == DeclKind.CLASS
                    && !te.getModifiers().contains(Modifier.ABSTRACT)
                    && !synthetic
                    && !generated
                    && (te.getNestingKind() == NestingKind.TOP_LEVEL || te.getNestingKind() == NestingKind.MEMBER)) {
                out.classStructures.add(
                        boilerplateAnalyzer.analyzeClass(node, getCurrentPath(), te, fqName, annos, locator));
            }

            declKeyStack.push(fqName);
            typeStack.push(te);
            try {
                super.visitClass(node, p);
            } finally {
                typeStack.pop();
                declKeyStack.pop();
            }
            if (kind == DeclKind.RECORD) {
                recordMissingRecordComponents(te, fqName, nPos, declPos, generated);
            }
            return null;
        }

        private void recordMissingRecordComponents(
                TypeElement te, String fqName, Pos nPos, Pos declPos, boolean generated) {
            for (var rc : te.getRecordComponents()) {
                var rcKey = symbols.memberKey(rc);
                if (!emittedRecordComponents.add(rcKey)) continue;
                var overridden = symbols.collectOverriddenKeys(rc.getAccessor());
                out.declarations.add(DeclFact.builder()
                        .key(rcKey)
                        .kind(DeclKind.RECORD_COMPONENT)
                        .name(rc.getSimpleName().toString())
                        .fqName(fqName + "." + rc.getSimpleName())
                        .ownerKey(fqName)
                        .ownerFqName(fqName)
                        .packageName(packageName)
                        .pos(nPos)
                        .declPos(declPos)
                        .visibility(Visibility.PRIVATE)
                        .isFinal(true)
                        .isGenerated(generated)
                        .isOverride(!overridden.isEmpty())
                        .overriddenKeys(overridden)
                        .fieldType(symbols.toTypeFact(rc.asType(), null, locator))
                        .initializerPure(true)
                        .build());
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
                        out.references.add(new RefFact(
                                currentDeclKey(),
                                supKey,
                                supKey.substring(0, hash),
                                RefKind.OVERRIDE,
                                pos,
                                null,
                                false));
                    }
                }
                return super.visitMethod(node, p);
            }

            var key = symbols.executableKey(ee);
            var isCtor = ee.getKind() == ElementKind.CONSTRUCTOR;
            var displayName = isCtor
                    ? owner.getSimpleName().toString()
                    : ee.getSimpleName().toString();
            var annos = symbols.extractAnnotations(node.getModifiers(), ee, getCurrentPath());
            var start = locator.startOffset(node);
            var end = locator.endOffset(node);
            var headerIdx = locator.findHeaderIndex(start, end, displayName);
            var synthetic = symbols.isSyntheticMethod(ee, owner, annos, displayName, start, end, locator);
            var generated = fileIsGenerated || SymbolKeys.hasGeneratedAnnotation(annos);
            if (!synthetic && !generated) {
                suppressAnnotations.addAll(
                        DirectiveScanner.suppressWarnings(node.getModifiers(), node, locator, lines));
            }
            var overridden = symbols.collectOverriddenKeys(ee);
            var isOverride = !overridden.isEmpty() || SymbolKeys.hasAnnotation(annos, "java.lang.Override");
            var hidesSuperMethod = !isCtor && symbols.hidesSuperStaticMethod(ee);

            var declPos = locator.posOfOffsets(start, end);
            var nPos = locator.namePosFromIndex(start, end, displayName, headerIdx);
            var retType = isCtor ? null : symbols.toTypeFact(ee.getReturnType(), node.getModifiers(), locator);
            var flow = constantFlow.analyzeParameters(node, ee, getCurrentPath(), locator);
            var params = symbols.extractParameters(node, ee, getCurrentPath(), locator, flow);
            var isRecordAccessor = owner.getKind() == ElementKind.RECORD
                    && !isCtor
                    && params.isEmpty()
                    && SymbolKeys.findRecordComponent(owner, ee.getSimpleName()) != null;
            var methodCtx = new MethodContext(key, ee, owner, annos, isOverride, isRecordAccessor, isTestUnit, retType);
            var bodyFact = bodyAnalyzer.analyzeBody(node, getCurrentPath(), methodCtx, locator);

            out.declarations.add(DeclFact.builder()
                    .key(key)
                    .kind(isCtor ? DeclKind.CONSTRUCTOR : DeclKind.METHOD)
                    .name(displayName)
                    .fqName(ownerFq + "." + displayName)
                    .ownerKey(ownerFq)
                    .ownerFqName(ownerFq)
                    .packageName(packageName)
                    .pos(nPos)
                    .declPos(declPos)
                    .visibility(SymbolKeys.visibilityOf(ee.getModifiers()))
                    .isStatic(ee.getModifiers().contains(Modifier.STATIC))
                    .isAbstract(ee.getModifiers().contains(Modifier.ABSTRACT))
                    .isFinal(ee.getModifiers().contains(Modifier.FINAL))
                    .isNative(ee.getModifiers().contains(Modifier.NATIVE))
                    .isSynthetic(synthetic || isRecordAccessor)
                    .isGenerated(generated)
                    .isOverride(isOverride)
                    .hidesSuperMethod(hidesSuperMethod)
                    .annotations(annos)
                    .overriddenKeys(overridden)
                    .returnType(retType)
                    .params(params)
                    .initializerPure(true)
                    .isDocumentedTestSeam(DirectiveScanner.isDocumentedTestSeam(lines, declPos))
                    .body(bodyFact)
                    .build());

            var pushedAsync = !isTestUnit && asyncState.enterMethod(ee, overridden);
            var outerMethod = currentMethod;
            var outerReassigned = reassignedParams;
            currentMethod = ee;
            reassignedParams = flow.reassigned();
            declKeyStack.push(key);
            if (synthetic) syntheticMethodDepth++;
            try {
                return super.visitMethod(node, p);
            } finally {
                currentMethod = outerMethod;
                reassignedParams = outerReassigned;
                if (synthetic) syntheticMethodDepth--;
                declKeyStack.pop();
                asyncState.exitMethod(pushedAsync);
            }
        }

        @Override
        public Void visitVariable(VariableTree node, Void p) {
            var el = trees.getElement(getCurrentPath());
            if (el instanceof VariableElement variable) {
                recordWholeValues(node, used -> {
                    wholeValues.collectHashed(variable.asType(), used);
                    if (node.getInitializer() != null) {
                        wholeValues.collectAssigned(variable.asType(), childPath(node.getInitializer()), used);
                    }
                });
            }
            if (el instanceof VariableElement ve
                    && (ve.getKind() == ElementKind.FIELD
                            || ve.getKind() == ElementKind.ENUM_CONSTANT
                            || ve.getKind() == ElementKind.RECORD_COMPONENT)
                    && ve.getEnclosingElement() instanceof TypeElement owner
                    && !owner.getQualifiedName().toString().isEmpty()) {
                var ownerFq = owner.getQualifiedName().toString();
                var key = symbols.memberKey(ve);
                var annos = symbols.extractAnnotations(node.getModifiers(), ve, getCurrentPath());

                RecordComponentElement recordComp = null;
                if (ve.getKind() == ElementKind.RECORD_COMPONENT
                        || (owner.getKind() == ElementKind.RECORD
                                && ve.getKind() == ElementKind.FIELD
                                && !ve.getModifiers().contains(Modifier.STATIC))) {
                    recordComp = SymbolKeys.findRecordComponent(owner, ve.getSimpleName());
                }
                var isRecordComp = ve.getKind() == ElementKind.RECORD_COMPONENT || recordComp != null;
                var declKind = isRecordComp
                        ? DeclKind.RECORD_COMPONENT
                        : (ve.getKind() == ElementKind.ENUM_CONSTANT ? DeclKind.ENUM_CONSTANT : DeclKind.FIELD);
                if (isRecordComp) emittedRecordComponents.add(key);
                var overridden = recordComp != null
                        ? symbols.collectOverriddenKeys(recordComp.getAccessor())
                        : List.<String>of();

                var synthetic = locator.startOffset(node) < 0 || SymbolKeys.hasAnnotation(annos, "lombok.Generated");
                var generated = fileIsGenerated || SymbolKeys.hasGeneratedAnnotation(annos);
                if (!synthetic && !generated)
                    suppressAnnotations.addAll(
                            DirectiveScanner.suppressWarnings(node.getModifiers(), node, locator, lines));
                var initPure = node.getInitializer() == null || AstTrees.isPureExpr(node.getInitializer());

                out.declarations.add(DeclFact.builder()
                        .key(key)
                        .kind(declKind)
                        .name(ve.getSimpleName().toString())
                        .fqName(ownerFq + "." + ve.getSimpleName())
                        .ownerKey(ownerFq)
                        .ownerFqName(ownerFq)
                        .packageName(packageName)
                        .pos(locator.namePos(node, ve.getSimpleName().toString()))
                        .declPos(locator.treePos(node))
                        .visibility(SymbolKeys.visibilityOf(ve.getModifiers()))
                        .isStatic(ve.getModifiers().contains(Modifier.STATIC))
                        .isFinal(ve.getModifiers().contains(Modifier.FINAL))
                        .isSynthetic(synthetic)
                        .isGenerated(generated)
                        .isOverride(!overridden.isEmpty())
                        .annotations(annos)
                        .overriddenKeys(overridden)
                        .fieldType(symbols.toTypeFact(ve.asType(), node.getModifiers(), locator))
                        .initializerPure(initPure)
                        .initialized(node.getInitializer() != null && !AstTrees.isNullLiteral(node.getInitializer()))
                        .build());

                declKeyStack.push(key);
                try {
                    return super.visitVariable(node, p);
                } finally {
                    declKeyStack.pop();
                }
            }
            if (!isTestUnit
                    && el instanceof VariableElement ve
                    && (ve.getKind() == ElementKind.LOCAL_VARIABLE || ve.getKind() == ElementKind.RESOURCE_VARIABLE)) {
                asyncState.recordVirtualThreadExecutorIfApplicable(node, ve, getCurrentPath());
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
                recordWholeValues(
                        node,
                        used -> wholeValues.collectFromCall(
                                ee, node.getArguments(), getCurrentPath(), node.getMethodSelect(), used));
                ownerFq = SymbolKeys.enclosingTypeFq(ee);
                methodName = ee.getSimpleName().toString();
                recordInvocationTarget(node, ee, ownerFq, methodName, pos);
            }

            if (isTestUnit) {
                return super.visitMethodInvocation(node, p);
            }
            asyncState.walkInvocation(
                    ownerFq,
                    methodName,
                    node,
                    getCurrentPath(),
                    child -> scan(child, p),
                    () -> super.visitMethodInvocation(node, p));
            return null;
        }

        private void recordInvocationTarget(
                MethodInvocationTree node, ExecutableElement ee, String ownerFq, String methodName, Pos pos) {
            var targetKey = symbols.executableKey(ee);
            out.references.add(new RefFact(currentDeclKey(), targetKey, ownerFq, RefKind.CALL, pos, null, false));
            if (ProxyAnnotations.isProxied(ee) && AstTrees.isCallOnThis(node.getMethodSelect())) {
                out.references.add(
                        new RefFact(currentDeclKey(), targetKey, ownerFq, RefKind.SELF_CALL, pos, null, false));
            }
            recordPackageDep(ownerFq, pos.line());
            var mutationRef = CallAndWriteClassifier.detectContainerMutation(
                    node, getCurrentPath(), methodName, currentDeclKey(), pos, locator, trees, symbols);
            if (mutationRef != null) out.references.add(mutationRef);
            var reflectiveAnnRef = ReflectiveAccessClassifier.detectReflectiveAnnotationQuery(
                    node, getCurrentPath(), ee, ownerFq, methodName, currentDeclKey(), pos, trees, symbols);
            if (reflectiveAnnRef != null) out.references.add(reflectiveAnnRef);
            out.references.addAll(ReflectiveAccessClassifier.detectReflectiveFieldAccess(
                    node, getCurrentPath(), ownerFq, methodName, currentDeclKey(), pos, trees, symbols));
            out.references.addAll(ReflectiveAccessClassifier.detectReflectiveMethodAccess(
                    node, getCurrentPath(), ownerFq, methodName, currentDeclKey(), pos, trees, symbols));

            var args = node.getArguments();
            var mockedType = CallAndWriteClassifier.detectMockedType(
                    ownerFq, methodName, args, getCurrentPath(), trees, symbols);
            var reflectiveClass = ReflectiveAccessClassifier.detectReflectiveClassLiteral(ownerFq, methodName, args);
            if (reflectiveClass != null) fileLiterals.add(reflectiveClass);
            var skipArgs = (args.isEmpty() && !ee.isVarArgs()) || ownerFq.startsWith("java.");
            if (!skipArgs) {
                out.calls.add(callFact(targetKey, args, ee, mockedType, List.of(), pos));
            } else if (mockedType != null) {
                out.calls.add(
                        new CallFact(currentDeclKey(), targetKey, List.of(), List.of(), mockedType, List.of(), pos));
            }

            var tc = timeAnalyzer.detectTimeCall(currentDeclKey(), ownerFq, methodName, node, getCurrentPath(), pos);
            if (tc != null) out.timeCalls.add(tc);
            recordBlockingCallIfAsync(ownerFq, methodName, ee, pos);
        }

        @Override
        public Void visitNewClass(NewClassTree node, Void p) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                var pos = locator.treePos(node);
                var targetKey = symbols.symbolKey(ee);
                var ownerFq = SymbolKeys.enclosingTypeFq(ee);
                recordWholeValues(node, used -> {
                    wholeValues.collectFromCall(ee, node.getArguments(), getCurrentPath(), null, used);
                    wholeValues.collectHashed(trees.getTypeMirror(getCurrentPath()), used);
                });
                if (targetKey != null) {
                    out.references.add(
                            new RefFact(currentDeclKey(), targetKey, ownerFq, RefKind.NEW, pos, null, false));
                    if (!ownerFq.isEmpty()) {
                        out.references.add(
                                new RefFact(currentDeclKey(), ownerFq, ownerFq, RefKind.TYPE, pos, null, false));
                        recordPackageDep(ownerFq, pos.line());
                    }
                    var args = node.getArguments();
                    if ((!args.isEmpty() || ee.isVarArgs()) && !ownerFq.startsWith("java.")) {
                        var bound =
                                CallAndWriteClassifier.classifyBoundMethodArgs(args, getCurrentPath(), trees, symbols);
                        out.calls.add(callFact(targetKey, args, ee, null, bound, pos));
                    }
                }
                var tc = timeAnalyzer.detectTimeConstructor(currentDeclKey(), ownerFq, node, getCurrentPath(), pos);
                if (tc != null) out.timeCalls.add(tc);
            }
            return super.visitNewClass(node, p);
        }

        @Override
        public Void visitBinary(BinaryTree node, Void p) {
            recordWholeValues(node, used -> wholeValues.collectConcatenated(node, getCurrentPath(), used));
            return super.visitBinary(node, p);
        }

        @Override
        public Void visitCompoundAssignment(CompoundAssignmentTree node, Void p) {
            recordWholeValues(node, used -> wholeValues.collectConcatenated(node, getCurrentPath(), used));
            return super.visitCompoundAssignment(node, p);
        }

        @Override
        public Void visitAssignment(AssignmentTree node, Void p) {
            recordWholeValues(
                    node,
                    used -> wholeValues.collectAssigned(
                            trees.getTypeMirror(childPath(node.getVariable())), childPath(node.getExpression()), used));
            return super.visitAssignment(node, p);
        }

        @Override
        public Void visitReturn(ReturnTree node, Void p) {
            var method = currentMethod;
            if (node.getExpression() != null && method != null) {
                recordWholeValues(
                        node,
                        used -> wholeValues.collectAssigned(
                                method.getReturnType(), childPath(node.getExpression()), used));
            }
            return super.visitReturn(node, p);
        }

        /// `case Point(var x, _)` reads the components it names.
        @Override
        public Void visitDeconstructionPattern(DeconstructionPatternTree node, Void p) {
            var pos = locator.treePos(node);
            for (var component : typeUses.componentsNamedBy(node, getCurrentPath())) {
                out.references.add(new RefFact(
                        currentDeclKey(),
                        symbols.memberKey(component),
                        SymbolKeys.enclosingTypeFq(component),
                        RefKind.READ,
                        pos,
                        null,
                        false));
            }
            return super.visitDeconstructionPattern(node, p);
        }

        private TreePath childPath(Tree child) {
            return new TreePath(getCurrentPath(), child);
        }

        private void recordWholeValues(Tree node, Consumer<Set<String>> collector) {
            var used = new TreeSet<String>();
            collector.accept(used);
            for (var fq : used) {
                var pos = locator.treePos(node);
                out.references.add(new RefFact(currentDeclKey(), fq, fq, RefKind.WHOLE_VALUE, pos, null, false));
            }
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
            var lambdaType = trees.getTypeMirror(getCurrentPath());
            if (node.getBodyKind() == LambdaExpressionTree.BodyKind.EXPRESSION
                    && wholeValues.hasObjectArgument(lambdaType)) {
                recordWholeValues(
                        node, used -> wholeValues.collectAssigned(objectType, childPath(node.getBody()), used));
            }
            recordFunctionalTargetType(lambdaType, locator.treePos(node));
            return super.visitLambdaExpression(node, p);
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree node, Void p) {
            var pos = locator.treePos(node);
            recordFunctionalTargetType(trees.getTypeMirror(getCurrentPath()), pos);
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ee) {
                var targetKey = symbols.symbolKey(ee);
                var ownerFq = SymbolKeys.enclosingTypeFq(ee);
                var methodName = ee.getSimpleName().toString();
                if (targetKey != null) {
                    out.references.add(
                            new RefFact(currentDeclKey(), targetKey, ownerFq, RefKind.METHOD_REF, pos, null, false));
                    recordPackageDep(ownerFq, pos.line());
                }
                recordBlockingCallIfAsync(ownerFq, methodName, ee, pos);
            }
            return super.visitMemberReference(node, p);
        }

        private void recordFunctionalTargetType(@Nullable TypeMirror tm, Pos pos) {
            if (tm == null) return;
            if (tm.getKind() == TypeKind.DECLARED
                    && tm instanceof DeclaredType dt
                    && dt.asElement() instanceof TypeElement te) {
                var fq = te.getQualifiedName().toString();
                if (!fq.isEmpty()) {
                    out.references.add(new RefFact(currentDeclKey(), fq, fq, RefKind.ANONYMOUS_IMPL, pos, null, false));
                }
            } else if (tm instanceof IntersectionType it) {
                for (var bound : it.getBounds()) recordFunctionalTargetType(bound, pos);
            }
        }

        private CallFact callFact(
                String targetKey,
                List<? extends ExpressionTree> args,
                ExecutableElement callee,
                @Nullable String mockedType,
                List<BoundMethodArg> boundMethodArgs,
                Pos pos) {
            return new CallFact(
                    currentDeclKey(),
                    targetKey,
                    bodyAnalyzer.classifyArgs(args, callee, getCurrentPath()),
                    constantFlow.argValues(args, getCurrentPath(), currentMethod, reassignedParams),
                    mockedType,
                    boundMethodArgs,
                    pos);
        }

        private void recordBlockingCallIfAsync(String ownerFq, String methodName, ExecutableElement ee, Pos pos) {
            if (isTestUnit) return;
            var bc = asyncState.detectBlockingCall(currentDeclKey(), ownerFq, methodName, ee, getCurrentPath(), pos);
            if (bc != null) out.blockingCalls.add(bc);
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
                    var kind = typeUses.kindOfClassLiteral(getCurrentPath(), te);
                    out.references.add(new RefFact(currentDeclKey(), fq, fq, kind, pos, null, false));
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
                ExternalResourceScanner.scanTextForFqNames(s, fileLiterals);
            }
            return super.visitLiteral(node, p);
        }

        @Override
        public Void visitThrow(ThrowTree node, Void p) {
            if (!isTestUnit) {
                var tf = ExceptionMessageMatchAnalyzer.extractThrowFact(node, currentDeclKey(), locator);
                if (tf != null) out.throwSites.add(tf);
            }
            return super.visitThrow(node, p);
        }

        @Override
        public Void visitTry(TryTree node, Void p) {
            if (!isTestUnit) {
                out.messageMatches.addAll(messageMatchAnalyzer.analyzeTryMessageMatches(
                        node, getCurrentPath(), currentDeclKey(), locator));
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
            if (CallAndWriteClassifier.isIgnoredRefNode(path, node, trees, symbols)) {
                return;
            }
            switch (trees.getElement(path)) {
                case TypeElement te -> {
                    var fq = te.getQualifiedName().toString();
                    if (!fq.isEmpty()) {
                        var pos = locator.treePos(node);
                        var kind = typeUses.kindOfTypeName(path);
                        out.references.add(new RefFact(currentDeclKey(), fq, fq, kind, pos, null, false));
                        recordPackageDep(fq, pos.line());
                    }
                }
                case VariableElement ve
                when ve.getKind() == ElementKind.FIELD || ve.getKind() == ElementKind.ENUM_CONSTANT ->
                    recordFieldAccess(path, node, ve);
                case null, default -> {}
            }
        }

        private void recordFieldAccess(TreePath path, Tree node, VariableElement ve) {
            var key = symbols.symbolKey(ve);
            if (key == null) return;
            var pos = locator.treePos(node);
            var ownerFq = SymbolKeys.enclosingTypeFq(ve);
            if (ve.getKind() == ElementKind.ENUM_CONSTANT) {
                var kind = TypeUseClassifier.isConstantComparison(path) ? RefKind.MATCH : RefKind.READ;
                out.references.add(new RefFact(currentDeclKey(), key, ownerFq, kind, pos, null, false));
                recordPackageDep(ownerFq, pos.line());
                return;
            }
            var stmtPos = syntheticMethodDepth > 0 ? null : locator.enclosingStatementPos(path);
            out.references.addAll(CallAndWriteClassifier.classifyFieldAccess(
                    path, currentDeclKey(), key, ownerFq, pos, stmtPos, trees, symbols));
            recordPackageDep(ownerFq, pos.line());
        }

        private void recordPackageDep(String targetFqName, int line) {
            if (isTestUnit || fileIsGenerated || targetFqName.isEmpty() || targetFqName.indexOf('.') <= 0) return;
            var targetPkg = SymbolKeys.packageFromFqName(targetFqName);
            if (targetPkg.isEmpty()
                    || targetPkg.equals(packageName)
                    || targetPkg.startsWith("java.")
                    || targetPkg.startsWith("javax.")
                    || targetPkg.startsWith("jakarta.")) {
                return;
            }
            if (recordedPkgDeps.add(targetPkg)) {
                out.packageDeps.add(new PackageDepFact(packageName, targetPkg, relPath, line));
            }
        }
    }
}

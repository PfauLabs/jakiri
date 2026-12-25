package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.deslop.jvm.flow.CodeUnit;
import io.pfaulabs.deslop.jvm.flow.FieldInfo;
import io.pfaulabs.deslop.jvm.flow.LibraryMethod;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.TypeInfo;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Writes the methods of a module as a {@link CodeUnit} for the analysis of what the program does. */
final class FlowExtractor {
    /** Holds the field initializers and initializer blocks, which every constructor runs first. */
    static final String FIELD_INITIALIZER = "<fields>";

    private static final String STATIC_INITIALIZER = "<clinit>";

    final Trees trees;
    final SourcePositions positions;
    final SymbolKeys symbols;
    final Types types;
    private final Elements elements;

    private String currentFile = "";
    private final List<Method> methods = new ArrayList<>();
    private final Map<String, TypeInfo> typeInfos = new TreeMap<>();
    private final Map<String, FieldInfo> fields = new TreeMap<>();
    private final Map<String, LibraryMethod> libraryMethods = new TreeMap<>();
    /** The names given to classes that have none. */
    private final Map<TypeElement, String> localTypes = new HashMap<>();
    /** What each function literal takes from the method around it. */
    private final Map<String, List<Element>> capturedByFunction = new TreeMap<>();

    FlowExtractor(Trees trees, SymbolKeys symbols, Elements elements, Types types) {
        this.trees = trees;
        this.positions = trees.getSourcePositions();
        this.symbols = symbols;
        this.types = types;
        this.elements = elements;
    }

    /** The file that is being written. */
    String file() {
        return currentFile;
    }

    CodeUnit unit() {
        return CodeUnit.of(methods, typeInfos, fields, libraryMethods);
    }

    void extract(CompilationUnitTree cu, String file) {
        currentFile = file;
        AstTrees.scan(new Walker(cu, file), new TreePath(cu));
    }

    void add(Method method) {
        methods.add(method);
    }

    @Nullable List<Element> capturedBy(String function) {
        return capturedByFunction.get(function);
    }

    void recordCaptured(String function, List<Element> captured) {
        capturedByFunction.put(function, List.copyOf(captured));
    }

    /** The name of a type without its arguments, and records what is known about the type. */
    String typeName(@Nullable TypeMirror mirror) {
        if (mirror == null) {
            return "";
        }
        if (mirror instanceof DeclaredType declared && declared.asElement() instanceof TypeElement type) {
            return typeName(type);
        }
        return symbols.erasedTypeName(mirror);
    }

    String typeName(TypeElement type) {
        var local = localTypes.get(type);
        if (local != null) {
            return local;
        }
        var name = type.getQualifiedName().toString();
        if (!name.isEmpty() && !typeInfos.containsKey(name)) {
            recordType(type, name, "");
        }
        return name;
    }

    /** A name for a class without one, which is unique because of the place of the class. */
    String anonymousTypeName(TypeElement type, TypeElement outer, CodeEmitter.Span at) {
        return localTypes.computeIfAbsent(type, t -> typeName(outer) + "$" + t.getSimpleName() + "@" + at.start());
    }

    /** The {@code close()} that a try with a resource of the type calls. */
    String closeMethod(@Nullable TypeMirror resource) {
        if (resource instanceof DeclaredType declared && declared.asElement() instanceof TypeElement type) {
            for (var member : elements.getAllMembers(type)) {
                if (member instanceof ExecutableElement method
                        && method.getSimpleName().contentEquals("close")
                        && method.getParameters().isEmpty()) {
                    return callee(method);
                }
            }
        }
        return "java.lang.AutoCloseable#close()";
    }

    private void recordType(TypeElement type, String name, String declaredIn) {
        // Filled in twice so that a type that is its own bound does not recurse forever.
        typeInfos.put(name, new TypeInfo(name, List.of(), type.getKind().isInterface(), declaredIn));
        var supertypes = new ArrayList<String>();
        if (type.getSuperclass() instanceof DeclaredType superclass) {
            supertypes.add(typeName(superclass));
        }
        for (var implemented : type.getInterfaces()) {
            supertypes.add(typeName(implemented));
        }
        typeInfos.put(name, new TypeInfo(name, supertypes, type.getKind().isInterface(), declaredIn));
    }

    /** The key of a field that is read or written, and records what is known about the field. */
    String field(VariableElement field) {
        var key = field.getEnclosingElement() instanceof TypeElement owner
                ? typeName(owner) + "#" + field.getSimpleName()
                : field.getSimpleName().toString();
        if (!fields.containsKey(key)) {
            var modifiers = field.getModifiers();
            fields.put(
                    key,
                    new FieldInfo(
                            key,
                            typeName(field.asType()),
                            modifiers.contains(Modifier.STATIC),
                            modifiers.contains(Modifier.FINAL),
                            modifiers.contains(Modifier.VOLATILE),
                            field.getKind() == ElementKind.ENUM_CONSTANT));
        }
        return key;
    }

    /** The key of a method that is called, and records which exceptions it declares. */
    String callee(ExecutableElement method) {
        var key = keyOf(method);
        if (!libraryMethods.containsKey(key)) {
            var thrown = method.getThrownTypes().stream()
                    .filter(t -> !(t instanceof TypeVariable))
                    .map(this::typeName)
                    .toList();
            libraryMethods.put(key, new LibraryMethod(key, thrown));
        }
        return key;
    }

    /** Like {@link SymbolKeys#executableKey}, but with a name for the owner even if the source gives it none. */
    String keyOf(ExecutableElement method) {
        var key = symbols.executableKey(method);
        return method.getEnclosingElement() instanceof TypeElement owner && key.startsWith("#")
                ? typeName(owner) + key
                : key;
    }

    private static boolean isField(@Nullable Element element, boolean isStatic) {
        return element != null
                && element.getKind() != ElementKind.RECORD_COMPONENT
                && element.getModifiers().contains(Modifier.STATIC) == isStatic;
    }

    static String fieldInitializerKey(String type) {
        return type + "#" + FIELD_INITIALIZER + "()";
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private final class Walker extends TreePathScanner<Void, Void> {
        private final CompilationUnitTree cu;
        private final String file;
        /** The classes around the current node, the innermost first. */
        private final Deque<TypeElement> classes = new ArrayDeque<>();
        /** The method around the current node, for the classes declared in it. */
        private final Deque<String> around = new ArrayDeque<>();
        /** Whether each of the classes around has a {@link #FIELD_INITIALIZER}. */
        private final Deque<Boolean> hasFieldInitializer = new ArrayDeque<>();

        @Override
        public Void visitClass(ClassTree node, Void p) {
            if (!(trees.getElement(getCurrentPath()) instanceof TypeElement type)) {
                return super.visitClass(node, p);
            }
            var name = type.getQualifiedName().toString();
            if (name.isEmpty()) {
                name = anonymousTypeName(type, classes.getFirst(), span(cu, node));
            }
            recordType(type, name, file);
            classes.push(type);
            initializer(node, name, true);
            hasFieldInitializer.push(initializer(node, name, false));
            super.visitClass(node, p);
            hasFieldInitializer.pop();
            classes.pop();
            return null;
        }

        private boolean initializer(ClassTree node, String name, boolean isStatic) {
            var parts = new ArrayList<TreePath>();
            for (var member : node.getMembers()) {
                var path = new TreePath(getCurrentPath(), member);
                var isPart = switch (member) {
                    case BlockTree block -> block.isStatic() == isStatic;
                    case VariableTree field ->
                        field.getInitializer() != null && isField(trees.getElement(path), isStatic);
                    default -> false;
                };
                if (isPart) {
                    parts.add(path);
                }
            }
            if (parts.isEmpty()) {
                return false;
            }
            var key = isStatic ? name + "#" + STATIC_INITIALIZER + "()" : fieldInitializerKey(name);
            var lowering = new MethodLowering(FlowExtractor.this, cu, List.copyOf(classes), null, key);
            var builder = Method.builder()
                    .key(key)
                    .owner(name)
                    .name(isStatic ? STATIC_INITIALIZER : FIELD_INITIALIZER)
                    .enclosing(around.peek())
                    .file(file)
                    .isStatic(isStatic)
                    .lock("")
                    .returnType("void")
                    .overrides(List.of())
                    .thrown(List.of());
            add(lowering.initializer(builder, parts, isStatic, node));
            return true;
        }

        @Override
        public Void visitMethod(MethodTree node, Void p) {
            if (!(trees.getElement(getCurrentPath()) instanceof ExecutableElement method)
                    || !(method.getEnclosingElement() instanceof TypeElement owner)) {
                return super.visitMethod(node, p);
            }
            var key = keyOf(method);
            var modifiers = method.getModifiers();
            var isConstructor = method.getKind() == ElementKind.CONSTRUCTOR;
            var ownerName = typeName(owner);
            var builder = Method.builder()
                    .key(key)
                    .owner(ownerName)
                    .name(method.getSimpleName().toString())
                    .enclosing(around.peek())
                    .file(file)
                    .isStatic(modifiers.contains(Modifier.STATIC))
                    .isConstructor(isConstructor)
                    .isAbstract(node.getBody() == null)
                    .lock(
                            !modifiers.contains(Modifier.SYNCHRONIZED)
                                    ? ""
                                    : modifiers.contains(Modifier.STATIC) ? ownerName : "this")
                    .returnType(typeName(method.getReturnType()))
                    .overrides(symbols.collectOverriddenKeys(method))
                    .thrown(method.getThrownTypes().stream()
                            .map(FlowExtractor.this::typeName)
                            .toList());
            var lowering = new MethodLowering(FlowExtractor.this, cu, List.copyOf(classes), null, key);
            add(lowering.method(builder, method, getCurrentPath(), node, hasFieldInitializer.getFirst()));
            around.push(key);
            super.visitMethod(node, p);
            around.pop();
            return null;
        }
    }

    CodeEmitter.Span span(CompilationUnitTree cu, Tree tree) {
        var start = positions.getStartPosition(cu, tree);
        var end = positions.getEndPosition(cu, tree);
        return start < 0 ? CodeEmitter.Span.NOWHERE : new CodeEmitter.Span((int) start, (int) Math.max(start, end));
    }
}

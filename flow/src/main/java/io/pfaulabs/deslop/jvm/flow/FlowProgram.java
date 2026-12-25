package io.pfaulabs.deslop.jvm.flow;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap; // determinism: lookup only
import java.util.function.Predicate;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** All the units together: which methods there are, and which of them a call may run. */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class FlowProgram {
    private static final String OBJECT = "java.lang.Object";
    /** With more implementations than this there is no telling which one a call runs. */
    static final int MAX_TARGETS = 4;

    /** Sorted by key. */
    private final Map<String, Method> methods = new TreeMap<>();

    private final Map<String, TypeInfo> types = new TreeMap<>();
    private final Map<String, FieldInfo> fields = new TreeMap<>();
    private final Map<String, LibraryMethod> libraryMethods = new TreeMap<>();
    private final Map<String, List<Method>> overriders = new TreeMap<>();
    private final Map<String, Set<String>> supertypes = new ConcurrentHashMap<>();
    /** Filled when something first asks for it. */
    private final Map<String, List<Caller>> callers = new TreeMap<>();

    /** Whether code outside of the program may override a method, given by its key. */
    private final Predicate<String> isOpen;

    /** Joins units. Code that is not among them may override the methods for which {@code isOpen} says so. */
    public static FlowProgram of(Collection<CodeUnit> units, Predicate<String> isOpen) {
        var program = new FlowProgram(isOpen);
        for (var unit : units) {
            for (var type : unit.types()) {
                program.types.merge(type.name(), type, (a, b) -> b.isInProgram() && !a.isInProgram() ? b : a);
            }
            for (var method : unit.methods()) {
                // Some projects have stubs of JDK classes that are not there in old versions.
                if (!method.owner().startsWith("java.")) {
                    program.methods.putIfAbsent(method.key(), method);
                }
            }
            unit.fields().forEach(f -> program.fields.putIfAbsent(f.key(), f));
            unit.libraryMethods().forEach(m -> program.libraryMethods.putIfAbsent(m.key(), m));
        }
        for (var method : program.methods.values()) {
            for (var overridden : method.overrides()) {
                program.overriders
                        .computeIfAbsent(overridden, k -> new ArrayList<>())
                        .add(method);
            }
        }
        return program;
    }

    public Collection<Method> methods() {
        return Collections.unmodifiableCollection(methods.values());
    }

    public @Nullable Method method(String key) {
        return methods.get(key);
    }

    /** What is known about a library method, or null for a method of the program or one that nothing calls. */
    public @Nullable LibraryMethod libraryMethod(String key) {
        return methods.containsKey(key) ? null : libraryMethods.get(key);
    }

    public Collection<TypeInfo> types() {
        return Collections.unmodifiableCollection(types.values());
    }

    public @Nullable FieldInfo field(String key) {
        return fields.get(key);
    }

    public @Nullable TypeInfo type(String name) {
        return types.get(name);
    }

    /** A call and the method that it is in. */
    public record Caller(Method method, Instruction call) {}

    /** The calls that may run the method, in the order of the methods that they are in. */
    public List<Caller> callers(Method method) {
        if (callers.isEmpty()) {
            for (var from : methods.values()) {
                for (var instruction : from.code()) {
                    if (instruction.isCall() || instruction.op() == Op.NEW) {
                        for (var target : targets(instruction)) {
                            callers.computeIfAbsent(target.key(), k -> new ArrayList<>())
                                    .add(new Caller(from, instruction));
                        }
                    }
                }
            }
        }
        return Collections.unmodifiableList(callers.getOrDefault(method.key(), List.of()));
    }

    private boolean isInProgram(String type) {
        var info = types.get(type);
        return info != null && info.isInProgram();
    }

    /** The methods that override {@code key}, directly or not. */
    List<Method> overriders(String key) {
        return Collections.unmodifiableList(overriders.getOrDefault(key, List.of()));
    }

    /** The type itself and all its supertypes that are known. */
    public Set<String> supertypes(String name) {
        var known = supertypes.get(name);
        if (known != null) {
            return known;
        }
        var found = new TreeSet<String>();
        var queue = new ArrayDeque<String>();
        queue.add(name);
        while (!queue.isEmpty()) {
            var next = queue.remove();
            if (found.add(next)) {
                var type = types.get(next);
                if (type != null) {
                    queue.addAll(type.supertypes());
                }
            }
        }
        var result = Collections.unmodifiableSet(found);
        supertypes.put(name, result);
        return result;
    }

    public boolean isSubtype(String name, String supertype) {
        return supertype.equals(OBJECT) || supertypes(name).contains(supertype);
    }

    /** The {@link #targets} of a call if these are all the methods that it may run, and none otherwise. */
    public List<Method> allTargets(Instruction call) {
        var few = fewTargets(call);
        var isClosed = call.op() != Op.CALL || (!isOpen.test(call.symbol()) && methods.containsKey(call.symbol()));
        return isClosed ? few : List.of();
    }

    /** The {@link #targets} of a call, or none if there are too many for them to say something about this call. */
    List<Method> fewTargets(Instruction call) {
        var all = targets(call);
        return all.size() > MAX_TARGETS ? List.of() : all;
    }

    /**
     * The methods of the program that a call may run. An empty list means that the call leaves the program, or that nothing
     * is known about it.
     */
    public List<Method> targets(Instruction call) {
        var declared = methods.get(call.symbol());
        if (call.op() != Op.CALL) {
            return declared == null || declared.isAbstract() ? List.of() : List.of(declared);
        }
        var receiver = call.detail();
        if (declared == null && !isInProgram(receiver)) {
            // Libraries have implementations of their own interfaces, and there is no telling which one it is.
            return List.of();
        }
        var candidates = new ArrayList<Method>();
        if (declared != null && !declared.isAbstract()) {
            candidates.add(declared);
        }
        for (var overrider : overriders.getOrDefault(call.symbol(), List.of())) {
            if (!overrider.isAbstract()) {
                candidates.add(overrider);
            }
        }
        if (candidates.size() < 2 || receiver.isEmpty() || !types.containsKey(receiver)) {
            return List.copyOf(candidates);
        }
        // An object of the receiver's type runs the method of its own class or of the nearest superclass that has one.
        var below =
                candidates.stream().filter(m -> isSubtype(m.owner(), receiver)).toList();
        var above = candidates.stream()
                .filter(m -> !m.owner().equals(receiver) && isSubtype(receiver, m.owner()))
                .toList();
        var nearest = above.stream()
                .filter(m ->
                        above.stream().noneMatch(o -> !o.owner().equals(m.owner()) && isSubtype(o.owner(), m.owner())))
                .toList();
        if (below.stream().anyMatch(m -> m.owner().equals(receiver))) {
            return below;
        }
        var result = new ArrayList<>(below);
        result.addAll(nearest);
        return List.copyOf(result.isEmpty() ? candidates : result);
    }
}

package io.pfaulabs.deslop.jvm.flow;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/** What a front end writes for one part of the program, such as a module. */
public record CodeUnit(
        List<Method> methods, List<TypeInfo> types, List<FieldInfo> fields, List<LibraryMethod> libraryMethods) {
    public static final CodeUnit EMPTY = new CodeUnit(List.of(), List.of(), List.of(), List.of());

    private static final Comparator<Method> ORDER =
            Comparator.comparing(Method::key).thenComparing(Method::file);

    public CodeUnit {
        methods = List.copyOf(methods);
        types = List.copyOf(types);
        fields = List.copyOf(fields);
        libraryMethods = List.copyOf(libraryMethods);
    }

    /** A unit in a fixed order, with only the types and library methods that the methods use. */
    public static CodeUnit of(
            Collection<Method> methods,
            Map<String, TypeInfo> types,
            Map<String, FieldInfo> fields,
            Map<String, LibraryMethod> libraryMethods) {
        var usedFields = new TreeMap<String, FieldInfo>();
        var usedMethods = new TreeMap<String, LibraryMethod>();
        var names = new ArrayDeque<String>();
        types.values().stream().filter(TypeInfo::isInProgram).forEach(t -> names.add(t.name()));
        for (var method : methods) {
            names.add(method.owner());
            names.addAll(method.thrown());
            method.regions().forEach(r -> names.addAll(r.types()));
            for (var instruction : method.code()) {
                names.add(instruction.type());
                names.add(instruction.detail());
                var field = fields.get(instruction.symbol());
                if (field != null) {
                    usedFields.put(field.key(), field);
                }
                var library = libraryMethods.get(instruction.symbol());
                if (library != null) {
                    usedMethods.put(library.key(), library);
                    names.addAll(library.thrown());
                }
            }
        }
        var usedTypes = new TreeMap<String, TypeInfo>();
        var seen = new TreeSet<String>();
        while (!names.isEmpty()) {
            var name = names.remove();
            var type = seen.add(name) ? types.get(name) : null;
            if (type != null) {
                usedTypes.put(name, type);
                names.addAll(type.supertypes());
            }
        }
        return new CodeUnit(
                methods.stream().sorted(ORDER).toList(),
                List.copyOf(usedTypes.values()),
                List.copyOf(usedFields.values()),
                List.copyOf(usedMethods.values()));
    }

    /** This unit without the code of {@code files}, and with what {@code replacement} has. */
    public CodeUnit replaceFiles(Set<String> files, CodeUnit replacement) {
        var kept = methods.stream().filter(m -> !files.contains(m.file()));
        var mergedTypes = new TreeMap<String, TypeInfo>();
        // Seen from the replaced files alone, the other classes of the unit look like those of a library.
        Stream.concat(types.stream().filter(t -> !files.contains(t.file())), replacement.types.stream())
                .forEach(t -> mergedTypes.merge(t.name(), t, (a, b) -> a.isInProgram() && !b.isInProgram() ? a : b));
        var mergedFields = new TreeMap<String, FieldInfo>();
        Stream.concat(fields.stream(), replacement.fields.stream()).forEach(f -> mergedFields.put(f.key(), f));
        var mergedLibrary = new TreeMap<String, LibraryMethod>();
        Stream.concat(libraryMethods.stream(), replacement.libraryMethods.stream())
                .forEach(m -> mergedLibrary.put(m.key(), m));
        return of(Stream.concat(kept, replacement.methods.stream()).toList(), mergedTypes, mergedFields, mergedLibrary);
    }
}

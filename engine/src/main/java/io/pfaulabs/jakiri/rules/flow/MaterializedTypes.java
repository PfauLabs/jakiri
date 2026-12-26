package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.TypeNames;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.TypeFact;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Finds the project types whose values code outside the build may create: a deserializer, an ORM, a configuration
/// binder, a web framework. That is every type annotated for one, handed to a call as `X.class` or as a type
/// argument of a library type, or passed to a method a framework calls, and whatever such types hold.
@UtilityClass
final class MaterializedTypes {
    /// `List<?>`, `Map<String, Object>` or a plain `List`, which do not say what is in them.
    private static final Pattern OPEN =
            Pattern.compile("(?s).*[<,]\\s*(?:\\?|(?:\\?\\s*extends\\s+)?(?:java\\.lang\\.)?Object)\\s*[,>].*"
                    + "|(?:java\\.util\\.)?(?:Collection|List|Map|Set)");

    static Set<String> find(Program program) {
        return closureOver(program).run();
    }

    /// Those types, and the ones whose values production code prints, compares, hashes or hands on as an object.
    static Set<String> findUsedAsWhole(Program program) {
        var closure = closureOver(program);
        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (Program.isTypeDecl(d.kind()) && isUsedAsWhole(program, d)) {
                closure.add(d.key());
            }
        }
        return closure.run();
    }

    private static Closure closureOver(Program program) {
        var closure = new Closure(program);
        for (var entry : program.prodDecls) {
            seed(program, entry, closure);
        }
        return closure;
    }

    private static boolean isUsedAsWhole(Program program, DeclFact type) {
        for (var ref : program.refsByTarget.getOrDefault(type.key(), List.of())) {
            if (ref.kind() == RefKind.WHOLE_VALUE
                    && program.isProductionFile(ref.pos().file())) {
                return true;
            }
        }
        return isExceptionWithToString(program, type);
    }

    /// Whoever logs an exception, or another one that it caused, prints it.
    private static boolean isExceptionWithToString(Program program, DeclFact type) {
        var structure = program.classStructuresByKey.get(type.key());
        var hasToString = program.declsByKey.containsKey(type.key() + "#toString()")
                || (structure != null && structure.hasLombok("ToString"));
        return hasToString
                && program.supertypeClosure(type.fqName()).stream()
                        .anyMatch(s -> s.equals("java.lang.Throwable")
                                || (s.startsWith("java.") && (s.endsWith("Exception") || s.endsWith("Error"))));
    }

    private static void seed(Program program, DeclEntry entry, Closure closure) {
        var d = entry.decl();
        if (Program.isTypeDecl(d.kind())) {
            if (isBoundType(program, d) || isHandedOver(program, d)) {
                closure.add(d.key());
            }
            return;
        }
        if (d.kind() == DeclKind.METHOD) {
            if (d.ownerFqName() != null && program.configClassFqNames.contains(d.ownerFqName())) {
                closure.addTypesIn(d.returnType()); // `Mode mode();` on a configuration interface
            }
            if (isCalledByFramework(program, d)) {
                closure.addTypesIn(d.returnType());
                if (d.returnType() != null
                        && OPEN.matcher(d.returnType().rawText()).matches()) {
                    new ReturnedTypes(program).in(d.key()).forEach(closure::add);
                }
                for (var param : d.params()) {
                    closure.addTypesIn(param.type());
                }
            }
            return;
        }
        var bound = program.hasConfigFieldAnnotation(d)
                || (program.hasFrameworkBindingAnnotation(d)
                        && !program.hasMatchingAnnotation(
                                d, program.models.boilerplate().fieldDiAnnotations()));
        if (bound) {
            closure.addTypesIn(d.fieldType());
            if (d.ownerKey() != null) {
                closure.add(d.ownerKey());
            }
        }
    }

    private static boolean isCalledByFramework(Program program, DeclFact method) {
        if (program.hasFrameworkBindingAnnotation(method)
                || program.isGraphqlResolverMethod(method)
                || !program.customAnnotations(method).isEmpty()) {
            return !program.hasMatchingAnnotation(
                    method, program.models.boilerplate().beanAnnotations());
        }
        var payload = program.models.reflection().payloadParamAnnotations();
        for (var param : method.params()) {
            if (program.hasMatchingParamAnnotation(param, payload)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBoundType(Program program, DeclFact type) {
        var models = program.models;
        return program.configClassFqNames.contains(type.fqName())
                || program.hasTypeOrSupertypeAnnotation(
                        type, models.reflection().serializerTypeAnnotations())
                || program.hasMatchingAnnotation(type, models.boilerplate().entityAnnotations())
                || !program.customAnnotations(type).isEmpty()
                || program.hasNativeMethod(type.key())
                || program.facts.externalRefs().nativeImageAllFieldsTypes().contains(type.fqName());
    }

    private static boolean isHandedOver(Program program, DeclFact type) {
        for (var ref : program.refsByTarget.getOrDefault(type.key(), List.of())) {
            if (handsTypeOver(ref)
                    && !isInsideType(ref, type)
                    && program.isProductionFile(ref.pos().file())) {
                return true;
            }
        }
        return false;
    }

    private static boolean handsTypeOver(RefFact ref) {
        return ref.kind() == RefKind.CLASS_LITERAL || ref.kind() == RefKind.TYPE_ARGUMENT;
    }

    /// `LoggerFactory.getLogger(Foo.class)` in `Foo` itself says nothing about its values.
    static boolean isInsideType(RefFact ref, DeclFact type) {
        var from = ref.fromDeclKey();
        return from != null
                && (from.equals(type.key()) || from.startsWith(type.key() + "#") || from.startsWith(type.key() + "."));
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class Closure {
        private final Program program;
        private final Set<String> found = new TreeSet<>();
        private final ArrayDeque<String> queue = new ArrayDeque<>();

        void add(String typeKey) {
            if (program.declaresType(typeKey) && found.add(typeKey)) {
                queue.add(typeKey);
            }
        }

        void addTypesIn(@Nullable TypeFact type) {
            TypeNames.collectTypeNames(type, this::add);
        }

        Set<String> run() {
            while (!queue.isEmpty()) {
                var key = queue.remove();
                for (var sub : program.implementorsBySuperFq.getOrDefault(key, Set.of())) {
                    add(sub);
                }
                var entry = program.declsByKey.get(key);
                if (entry == null || isBean(entry.decl())) {
                    continue; // a container passes beans each other; it makes up none of the data in them
                }
                for (var sup : entry.decl().supertypes()) {
                    add(sup);
                }
                for (var member : program.declsByOwner.getOrDefault(key, List.of())) {
                    var d = member.decl();
                    if (d.isInstanceField()) {
                        addTypesIn(d.fieldType());
                    }
                }
            }
            return found;
        }

        private boolean isBean(DeclFact type) {
            return !program.configClassFqNames.contains(type.fqName())
                    && (program.hasMatchingAnnotation(
                                    type, program.models.boilerplate().beanAnnotations())
                            || program.hasMatchingAnnotation(
                                    type, program.models.roots().instantiatedAnnotations()));
        }
    }
}

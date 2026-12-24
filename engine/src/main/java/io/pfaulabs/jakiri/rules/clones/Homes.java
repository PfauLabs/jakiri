package io.pfaulabs.jakiri.rules.clones;

import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Reach;
import io.pfaulabs.jakiri.rules.clones.Difference.Need;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Says where code that several methods share can live. */
@RequiredArgsConstructor
final class Homes {
    static final String SUPERCLASS = "a common superclass";

    private final Program program;
    private final Reach reach;

    /**
     * The closest place that all the methods can call, or null if the build has none.
     *
     * @param shared the statements of the first method that go there
     * @param places where the methods differ
     */
    @Nullable String of(List<Code> codes, Blocks.Place shared, List<Difference> places) {
        var first = codes.getFirst();
        var hasOwnState = places.stream().anyMatch(d -> d.need() == Need.OWN_STATE);
        var useOwnMembers = hasOwnState || places.stream().anyMatch(d -> d.need() == Need.OWN_MEMBER);
        var owner = program.topLevelOwner(first.decl().key());
        if (codes.stream()
                .allMatch(c -> Objects.equals(c.decl().ownerKey(), first.decl().ownerKey()))) {
            return "`" + Program.simpleName(owner) + "`";
        }
        if (hasOwnState && !canHaveOneSuperclass(codes)) {
            return null; // the field cannot move to a place that both see
        }
        // What they do on `this` with inherited members only a class above all of them can do.
        var inherited = shared.code().ownersOfThis(shared.first(), shared.code().end(shared.last()));
        if (!codes.stream()
                .allMatch(c -> reach.isSubtype(c.decl().ownerKey(), first.decl().ownerKey()))) {
            inherited.remove(first.decl().ownerKey());
        }
        if (inherited.isEmpty()
                && !useOwnMembers
                && codes.stream()
                        .allMatch(c -> program.topLevelOwner(c.decl().key()).equals(owner))) {
            return "`" + Program.simpleName(owner) + "`";
        }
        if (!inherited.isEmpty() && !inherited.contains("")) {
            return inherited.stream()
                    .filter(type -> inherited.stream().allMatch(above -> reach.isSubtype(type, above)))
                    .filter(type -> codes.stream()
                            .allMatch(c -> reach.isSubtype(c.decl().ownerKey(), type)))
                    .findFirst()
                    .map(type -> "`" + Program.simpleName(type) + "`")
                    .orElse(null);
        }
        if ((useOwnMembers || !inherited.isEmpty()) && canHaveOneSuperclass(codes)) {
            return SUPERCLASS;
        }
        var unit = first.entry.unit();
        if (codes.stream().allMatch(c -> c.entry.unit().unitId().equals(unit.unitId()))) {
            var packageName = first.decl().packageName();
            return codes.stream().allMatch(c -> c.decl().packageName().equals(packageName))
                    ? "package `" + packageName + "`"
                    : "a class that all of them can use";
        }
        var module = module(codes);
        if (module == null) {
            return null;
        }
        var name = "module `" + module.projectPath() + "`";
        return isOwn(module, codes) ? name : "a module that all of them can use, such as " + name;
    }

    /** The module that all the methods can use, and that can use the types of the code. */
    @Nullable UnitFacts module(List<Code> codes) {
        var needed = new TreeSet<String>();
        return program.facts.units().stream()
                .filter(home -> !home.isTest() && codes.stream().allMatch(c -> reach.canUse(c.entry.unit(), home)))
                .filter(home -> isOwn(home, codes) || seesTypes(home, codes, needed))
                // One of their own modules, or else the one that the fewest others see.
                .min(Comparator.comparingInt((UnitFacts home) -> isOwn(home, codes) ? 0 : 1)
                        .thenComparingInt(reach::dependents)
                        .thenComparing(UnitFacts::unitId))
                .orElse(null);
    }

    private boolean seesTypes(UnitFacts home, List<Code> codes, Set<String> needed) {
        if (needed.isEmpty()) {
            // A type that only some of them use is a type parameter.
            needed.addAll(codes.getFirst().projectTypes());
            codes.forEach(code -> needed.retainAll(code.projectTypes()));
        }
        return needed.stream()
                .map(program.declsByKey::get)
                .allMatch(type -> type == null || reach.canUse(home, type.unit()));
    }

    /** No class has a superclass that another one lacks, as far as the build shows. */
    private boolean canHaveOneSuperclass(List<Code> codes) {
        var superclasses = new TreeSet<Set<String>>(Comparator.comparing(Object::toString));
        for (var code : codes) {
            var owner = code.decl().ownerKey() == null
                    ? null
                    : program.declsByKey.get(code.decl().ownerKey());
            if (owner == null || owner.decl().kind() != DeclKind.CLASS) {
                return false;
            }
            var own = new TreeSet<>(owner.decl().supertypes());
            own.removeIf(type -> {
                var known = program.declsByKey.get(type);
                return known != null && known.decl().kind() == DeclKind.INTERFACE;
            });
            superclasses.add(own);
        }
        return superclasses.size() == 1;
    }

    private static boolean isOwn(UnitFacts home, List<Code> codes) {
        return codes.stream().anyMatch(c -> c.entry.unit().unitId().equals(home.unitId()));
    }
}

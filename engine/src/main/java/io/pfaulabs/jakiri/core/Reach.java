package io.pfaulabs.jakiri.core;

import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/** Which code can call which. */
public final class Reach {
    private final Program program;
    private final Map<String, Set<String>> dependencies;
    private final Map<String, Integer> dependents;

    public Reach(Program program) {
        this.program = program;
        this.dependencies = computeTransitiveUnitDeps(program.facts.units());
        this.dependents = computeTransitiveDependentCounts(dependencies);
    }

    /** The code of {@code from} sees the classes of {@code to}. */
    public boolean canUse(UnitFacts from, UnitFacts to) {
        return from.unitId().equals(to.unitId())
                || dependencies.getOrDefault(from.unitId(), Set.of()).contains(to.unitId());
    }

    /** How many source sets see the classes of {@code unit}. */
    public int dependents(UnitFacts unit) {
        return dependents.getOrDefault(unit.unitId(), 0);
    }

    /** A call of {@code target} compiles where {@code caller} is, if their source sets allow it. */
    public boolean canCall(DeclFact caller, DeclFact target) {
        if (!isMemberAccessible(caller, target)) {
            return false;
        }
        if (!target.isStatic()) {
            if (caller.isStatic()) {
                return false;
            }
            return isSubtype(caller.ownerKey(), target.ownerKey());
        }
        return true;
    }

    private boolean isMemberAccessible(DeclFact caller, DeclFact target) {
        if (!isVisibilityAccessible(caller, target.visibility(), target.ownerKey(), target.packageName())) {
            return false;
        }
        var ownerKey = target.ownerKey();
        while (ownerKey != null) {
            var ownerEntry = program.declsByKey.get(ownerKey);
            if (ownerEntry == null) {
                break;
            }
            var owner = ownerEntry.decl();
            if (!isVisibilityAccessible(caller, owner.visibility(), owner.ownerKey(), owner.packageName())) {
                return false;
            }
            ownerKey = owner.ownerKey();
        }
        return true;
    }

    private boolean isVisibilityAccessible(
            DeclFact caller, Visibility visibility, @Nullable String targetOwnerKey, String targetPackage) {
        return switch (visibility) {
            case PUBLIC -> true;
            case PACKAGE -> caller.packageName().equals(targetPackage);
            case PROTECTED ->
                caller.packageName().equals(targetPackage) || isSubtype(caller.ownerKey(), targetOwnerKey);
            case PRIVATE -> sameTopLevelType(caller.ownerKey(), targetOwnerKey);
        };
    }

    public boolean isSubtype(@Nullable String subTypeKey, @Nullable String superTypeKey) {
        return subTypeKey != null
                && superTypeKey != null
                && program.supertypeClosure(subTypeKey).contains(superTypeKey);
    }

    private boolean sameTopLevelType(@Nullable String typeKeyA, @Nullable String typeKeyB) {
        return typeKeyA != null
                && typeKeyB != null
                && program.topLevelOwner(typeKeyA).equals(program.topLevelOwner(typeKeyB));
    }

    private static Map<String, Set<String>> computeTransitiveUnitDeps(List<UnitFacts> units) {
        var allIds = new TreeSet<String>();
        for (var u : units) {
            allIds.add(u.unitId());
        }
        var direct = buildDirectUnitDeps(units, allIds);
        var trans = new TreeMap<String, Set<String>>();
        for (var id : allIds) {
            var reachable = new TreeSet<String>();
            var queue = new ArrayDeque<>(direct.getOrDefault(id, Set.of()));
            while (!queue.isEmpty()) {
                var cur = queue.poll();
                if (!cur.equals(id) && reachable.add(cur)) {
                    queue.addAll(direct.getOrDefault(cur, Set.of()));
                }
            }
            trans.put(id, reachable);
        }
        return trans;
    }

    private static Map<String, Set<String>> buildDirectUnitDeps(List<UnitFacts> units, Set<String> allIds) {
        var direct = new TreeMap<String, Set<String>>();
        for (var u : units) {
            var deps = new TreeSet<String>();
            for (var dep : u.dependencies()) {
                if (allIds.contains(dep) && !dep.equals(u.unitId())) {
                    deps.add(dep);
                }
            }
            if (!u.sourceSet().equals("main")) {
                var ownMain = u.projectPath() + "/main";
                if (allIds.contains(ownMain) && !ownMain.equals(u.unitId())) {
                    deps.add(ownMain);
                }
            }
            direct.put(u.unitId(), deps);
        }
        return direct;
    }

    private static Map<String, Integer> computeTransitiveDependentCounts(Map<String, Set<String>> transDeps) {
        var counts = new TreeMap<String, Integer>();
        for (var deps : transDeps.values()) {
            for (var dep : deps) {
                counts.merge(dep, 1, Integer::sum);
            }
        }
        return counts;
    }
}

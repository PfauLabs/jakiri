package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Reports production methods whose normalized, symbol-resolved AST bodies are identical to another
 * method once local variable and parameter names are alpha-renamed.
 */
@UtilityClass
public final class SemanticCloneRule {
    private static final int MIN_AST_NODES = 20;
    private static final int MIN_STATEMENTS = 3;
    private static final Set<String> BOILERPLATE_METHODS = Set.of(
            "equals", "hashCode", "toString", "compareTo"
    );

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("semantic-clone");
        var byHash = new TreeMap<String, List<DeclEntry>>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.METHOD || d.body() == null || d.body().cloneFact() == null) continue;
            if (!program.isLive(d.key())) continue;
            if (BOILERPLATE_METHODS.contains(d.name())) continue;

            var cf = d.body().cloneFact();
            if (cf.nodeCount() < MIN_AST_NODES || cf.statementCount() < MIN_STATEMENTS) continue;
            byHash.computeIfAbsent(cf.hash(), k -> new ArrayList<>()).add(entry);
        }

        var transDeps = computeTransitiveUnitDeps(program.facts.units());
        var transDependentCounts = computeTransitiveDependentCounts(transDeps);
        var unitArtifacts = indexUnitArtifacts(program.facts.units());

        var findings = new ArrayList<Finding.Item>();
        for (var group : byHash.values()) {
            if (group.size() < 2) continue;
            group.sort(Comparator
                    .comparing((DeclEntry e) -> !program.isExternalApi(e))
                    .thenComparingInt(e -> -Program.visibilityRank(e.decl().visibility()))
                    .thenComparingInt(e -> -transDependentCounts.getOrDefault(e.unit().unitId(), 0))
                    .thenComparing(e -> e.decl().pos()));

            for (var i = 1; i < group.size(); i++) {
                var dupEntry = group.get(i);
                var dup = dupEntry.decl();
                if (restoresAnyAncestorInGroup(program, dup, group)) {
                    continue;
                }
                var canonEntry = findCompatibleCanonical(program, dupEntry, group, i, unitArtifacts);
                if (canonEntry == null) {
                    continue;
                }
                var canonical = canonEntry.decl();
                var sameFile = canonical.pos().file().equals(dup.pos().file());
                var where = sameFile
                        ? "line " + canonical.pos().line()
                        : canonical.pos().file() + ":" + canonical.pos().line() + ":" + canonical.pos().column();
                var fix = buildFixMessage(program, dupEntry, canonEntry, transDeps);
                findings.add(new Finding.Item(
                        rule,
                        dup.key(),
                        "`" + dup.fqName() + "` repeats the logic of `" + canonical.fqName() + "` in " + canonical.pos().file(),
                        dup.pos(),
                        List.of(
                                "with locals renamed, the parameters and body match `" + canonical.fqName()
                                        + "` at " + where + " (" + dup.body().cloneFact().statementCount() + " statements)",
                                "both resolve every non-local call, field, and type to the same declarations"
                        ),
                        fix,
                        "the two copies are meant to evolve independently — suppress with `" + rule.suppression() + "`",
                        null
                ));
            }
        }
        return findings;
    }

    private static DeclEntry findCompatibleCanonical(
            Program program,
            DeclEntry dupEntry,
            List<DeclEntry> group,
            int dupIdx,
            Map<String, Map<String, Set<String>>> unitArtifacts
    ) {
        var dup = dupEntry.decl();
        for (var j = 0; j < dupIdx; j++) {
            var candEntry = group.get(j);
            var cand = candEntry.decl();
            if (isSiblingOverridePair(cand, dup)) {
                continue;
            }
            if (restoresGrandparentBehavior(program, cand, dup)) {
                continue;
            }
            if (hasConflictingArtifactVersion(candEntry.unit(), dupEntry.unit(), unitArtifacts)) {
                continue;
            }
            return candEntry;
        }
        return null;
    }

    private static boolean restoresAnyAncestorInGroup(Program program, DeclFact dup, List<DeclEntry> group) {
        if (dup.overriddenKeys().size() < 2) {
            return false;
        }
        for (var entry : group) {
            var other = entry.decl();
            if (!other.key().equals(dup.key()) && restoresGrandparentBehavior(program, dup, other)) {
                return true;
            }
        }
        return false;
    }

    private static boolean restoresGrandparentBehavior(Program program, DeclFact descendant, DeclFact ancestor) {
        if (!descendant.overriddenKeys().contains(ancestor.key())) {
            return false;
        }
        for (var midKey : descendant.overriddenKeys()) {
            if (midKey.equals(ancestor.key())) {
                continue;
            }
            var mid = program.declsByKey.get(midKey);
            if (mid != null && mid.decl().overriddenKeys().contains(ancestor.key())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSiblingOverridePair(DeclFact a, DeclFact b) {
        if (a.overriddenKeys().isEmpty() || b.overriddenKeys().isEmpty()) {
            return false;
        }
        if (a.overriddenKeys().contains(b.key()) || b.overriddenKeys().contains(a.key())) {
            return false;
        }
        for (var key : a.overriddenKeys()) {
            if (b.overriddenKeys().contains(key)) {
                return true;
            }
        }
        return false;
    }

    private static String buildFixMessage(
            Program program,
            DeclEntry dupEntry,
            DeclEntry canonEntry,
            Map<String, Set<String>> transDeps
    ) {
        var dup = dupEntry.decl();
        var canonical = canonEntry.decl();
        var unitReachable = isUnitReachable(dupEntry.unit(), canonEntry.unit(), transDeps);
        if (!unitReachable) {
            return "extract shared logic from `" + dup.fqName() + "` and `" + canonical.fqName()
                    + "` into a shared helper in a shared module";
        }
        if (dup.isOverride() || !canCallDirectly(program, dup, canonical)) {
            return "extract shared logic from `" + dup.fqName() + "` and `" + canonical.fqName()
                    + "` into a shared helper";
        }
        return "call `" + canonical.fqName() + "` instead and remove `" + dup.name() + "`";
    }

    private static boolean isUnitReachable(
            UnitFacts fromUnit,
            UnitFacts toUnit,
            Map<String, Set<String>> transDeps
    ) {
        return fromUnit.unitId().equals(toUnit.unitId())
                || transDeps.getOrDefault(fromUnit.unitId(), Set.of()).contains(toUnit.unitId());
    }

    private static boolean canCallDirectly(Program program, DeclFact caller, DeclFact target) {
        if (!isMemberAccessible(program, caller, target)) {
            return false;
        }
        if (!target.isStatic()) {
            if (caller.isStatic()) {
                return false;
            }
            return isSubtype(program, caller.ownerKey(), target.ownerKey());
        }
        return true;
    }

    private static boolean isMemberAccessible(Program program, DeclFact caller, DeclFact target) {
        if (!isVisibilityAccessible(program, caller, target.visibility(), target.ownerKey(), target.packageName())) {
            return false;
        }
        var ownerKey = target.ownerKey();
        while (ownerKey != null) {
            var ownerEntry = program.declsByKey.get(ownerKey);
            if (ownerEntry == null) {
                break;
            }
            var owner = ownerEntry.decl();
            if (!isVisibilityAccessible(program, caller, owner.visibility(), owner.ownerKey(), owner.packageName())) {
                return false;
            }
            ownerKey = owner.ownerKey();
        }
        return true;
    }

    private static boolean isVisibilityAccessible(
            Program program,
            DeclFact caller,
            Visibility visibility,
            String targetOwnerKey,
            String targetPackage
    ) {
        return switch (visibility) {
            case PUBLIC -> true;
            case PACKAGE -> caller.packageName().equals(targetPackage);
            case PROTECTED -> caller.packageName().equals(targetPackage)
                    || isSubtype(program, caller.ownerKey(), targetOwnerKey);
            case PRIVATE -> sameTopLevelType(program, caller.ownerKey(), targetOwnerKey);
        };
    }

    private static boolean isSubtype(Program program, String subTypeKey, String superTypeKey) {
        return subTypeKey != null
                && superTypeKey != null
                && program.supertypeClosure(subTypeKey).contains(superTypeKey);
    }

    private static boolean sameTopLevelType(Program program, String typeKeyA, String typeKeyB) {
        if (typeKeyA == null || typeKeyB == null) {
            return false;
        }
        return topLevelTypeKey(program, typeKeyA).equals(topLevelTypeKey(program, typeKeyB));
    }

    private static String topLevelTypeKey(Program program, String typeKey) {
        var cur = typeKey;
        while (cur != null) {
            var entry = program.declsByKey.get(cur);
            if (entry == null || entry.decl().ownerKey() == null) {
                return cur;
            }
            cur = entry.decl().ownerKey();
        }
        return typeKey;
    }

    private static Map<String, Set<String>> computeTransitiveUnitDeps(List<UnitFacts> units) {
        var allIds = new TreeSet<String>();
        for (var u : units) {
            allIds.add(u.unitId());
        }
        var direct = new TreeMap<String, Set<String>>();
        for (var u : units) {
            var deps = new TreeSet<String>();
            for (var dep : u.dependencies()) {
                if (allIds.contains(dep) && !dep.equals(u.unitId())) {
                    deps.add(dep);
                }
            }
            if (!"main".equals(u.sourceSet())) {
                var ownMain = u.projectPath() + "/main";
                if (allIds.contains(ownMain) && !ownMain.equals(u.unitId())) {
                    deps.add(ownMain);
                }
            }
            direct.put(u.unitId(), deps);
        }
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

    private static Map<String, Integer> computeTransitiveDependentCounts(Map<String, Set<String>> transDeps) {
        var counts = new TreeMap<String, Integer>();
        for (var deps : transDeps.values()) {
            for (var dep : deps) {
                counts.merge(dep, 1, Integer::sum);
            }
        }
        return counts;
    }

    private static Map<String, Map<String, Set<String>>> indexUnitArtifacts(List<UnitFacts> units) {
        var byUnit = new TreeMap<String, Map<String, Set<String>>>();
        for (var u : units) {
            if (u.externalArtifacts().isEmpty()) {
                continue;
            }
            var byGa = new TreeMap<String, Set<String>>();
            for (var coord : u.externalArtifacts()) {
                indexExternalArtifact(coord, byGa);
            }
            if (!byGa.isEmpty()) {
                byUnit.put(u.unitId(), byGa);
            }
        }
        return byUnit;
    }

    private static void indexExternalArtifact(String coord, Map<String, Set<String>> byGa) {
        if (coord == null || coord.isEmpty()) {
            return;
        }
        var first = coord.indexOf(':');
        if (first <= 0) {
            return;
        }
        var second = coord.indexOf(':', first + 1);
        if (second <= first + 1 || second + 1 >= coord.length()) {
            return;
        }
        var ga = coord.substring(0, second);
        var rest = coord.substring(second + 1);
        var third = rest.indexOf(':');
        var version = third >= 0 ? rest.substring(0, third) : rest;
        if (!version.isEmpty()) {
            byGa.computeIfAbsent(ga, k -> new TreeSet<>()).add(version);
        }
    }

    private static boolean hasConflictingArtifactVersion(
            UnitFacts u1,
            UnitFacts u2,
            Map<String, Map<String, Set<String>>> unitArtifacts
    ) {
        if (u1.unitId().equals(u2.unitId())) {
            return false;
        }
        var a1 = unitArtifacts.get(u1.unitId());
        var a2 = unitArtifacts.get(u2.unitId());
        if (a1 == null || a2 == null) {
            return false;
        }
        for (var e : a1.entrySet()) {
            var v2 = a2.get(e.getKey());
            if (v2 != null && !e.getValue().equals(v2)) {
                return true;
            }
        }
        return false;
    }
}

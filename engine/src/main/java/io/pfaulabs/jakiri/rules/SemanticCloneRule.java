package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.CloneFact;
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
import org.jspecify.annotations.Nullable;

/**
 * Reports production methods whose normalized, symbol-resolved AST bodies are identical to another
 * method once local variable and parameter names are alpha-renamed.
 */
@UtilityClass
public final class SemanticCloneRule {
    private static final int MIN_AST_NODES = 20;
    private static final int MIN_STATEMENTS = 3;

    private record CloneCandidate(DeclEntry entry, CloneFact cloneFact) {
        DeclFact decl() {
            return entry.decl();
        }

        UnitFacts unit() {
            return entry.unit();
        }
    }

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var byHash = new TreeMap<String, List<CloneCandidate>>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            var body = d.body();
            var cf = body != null ? body.cloneFact() : null;
            if (d.kind() != DeclKind.METHOD || cf == null) continue;
            if (!program.isLive(d.key())) continue;
            if (Program.isStandardObjectMethod(d)) continue;

            if (cf.nodeCount() < MIN_AST_NODES || cf.statementCount() < MIN_STATEMENTS) continue;
            byHash.computeIfAbsent(cf.hash(), k -> new ArrayList<>()).add(new CloneCandidate(entry, cf));
        }

        var duplicateGroups = new ArrayList<List<CloneCandidate>>();
        for (var group : byHash.values()) {
            if (group.size() >= 2) {
                duplicateGroups.add(group);
            }
        }
        if (duplicateGroups.isEmpty()) {
            return List.of();
        }

        var transDeps = computeTransitiveUnitDeps(program.facts.units());
        var transDependentCounts = computeTransitiveDependentCounts(transDeps);

        var findings = new ArrayList<Finding.Item>();
        for (var group : duplicateGroups) {
            group.sort(Comparator.comparing((CloneCandidate c) -> isDeprecated(program, c.decl()))
                    .thenComparing(c -> !program.isExternalApi(c.entry()))
                    .thenComparingInt(c -> -Program.visibilityRank(c.decl().visibility()))
                    .thenComparingInt(
                            c -> -transDependentCounts.getOrDefault(c.unit().unitId(), 0))
                    .thenComparing(c -> c.decl().pos()));

            for (var i = 1; i < group.size(); i++) {
                var dupCandidate = group.get(i);
                var dup = dupCandidate.decl();
                if (restoresAnyAncestorInGroup(program, dup, group)) {
                    continue;
                }
                var canonCandidate = findCompatibleCanonical(program, dupCandidate, group, i);
                if (canonCandidate == null) {
                    continue;
                }
                var canonical = canonCandidate.decl();
                var sameFile = canonical.pos().file().equals(dup.pos().file());
                var where = sameFile
                        ? "line " + canonical.pos().line()
                        : canonical.pos().location();
                var fix = buildFixMessage(program, dupCandidate.entry(), canonCandidate.entry(), transDeps);
                findings.add(Finding.Item.builder()
                        .rule(rule)
                        .key(dup.key())
                        .message("`" + dup.fqName() + "` repeats the logic of `" + canonical.fqName() + "` in "
                                + canonical.pos().file())
                        .pos(dup.pos())
                        .evidence(List.of(
                                "with locals renamed, the parameters and body match `" + canonical.fqName()
                                        + "` at " + where + " ("
                                        + dupCandidate.cloneFact().statementCount()
                                        + " statements)",
                                "both resolve every non-local call, field, and type to the same declarations"))
                        .fix(fix)
                        .legitIf("the two copies are meant to evolve independently — suppress with `"
                                + rule.suppression() + "`")
                        .build());
            }
        }
        return List.copyOf(findings);
    }

    private static @Nullable CloneCandidate findCompatibleCanonical(
            Program program, CloneCandidate dupEntry, List<CloneCandidate> group, int dupIdx) {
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
            if (hasConflictingExternalTypeOrigin(program, candEntry, dupEntry)) {
                continue;
            }
            return candEntry;
        }
        return null;
    }

    private static boolean restoresAnyAncestorInGroup(Program program, DeclFact dup, List<CloneCandidate> group) {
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
            Program program, DeclEntry dupEntry, DeclEntry canonEntry, Map<String, Set<String>> transDeps) {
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
        if (program.isExternalApi(dupEntry)) {
            return "delegate `" + dup.fqName() + "` to `" + canonical.fqName() + "` to preserve the public API";
        }
        return "call `" + canonical.fqName() + "` instead and remove `" + dup.name() + "`";
    }

    private static boolean isDeprecated(Program program, DeclFact d) {
        if (hasDeprecatedAnnotation(d)) {
            return true;
        }
        var ownerKey = d.ownerKey();
        while (ownerKey != null) {
            var ownerEntry = program.declsByKey.get(ownerKey);
            if (ownerEntry == null) {
                break;
            }
            if (hasDeprecatedAnnotation(ownerEntry.decl())) {
                return true;
            }
            ownerKey = ownerEntry.decl().ownerKey();
        }
        return false;
    }

    private static boolean hasDeprecatedAnnotation(DeclFact d) {
        for (var a : d.annotations()) {
            if (a.fqName().equals("java.lang.Deprecated") || a.simpleName().equals("Deprecated")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUnitReachable(UnitFacts fromUnit, UnitFacts toUnit, Map<String, Set<String>> transDeps) {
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
            @Nullable String targetOwnerKey,
            String targetPackage) {
        return switch (visibility) {
            case PUBLIC -> true;
            case PACKAGE -> caller.packageName().equals(targetPackage);
            case PROTECTED ->
                caller.packageName().equals(targetPackage) || isSubtype(program, caller.ownerKey(), targetOwnerKey);
            case PRIVATE -> sameTopLevelType(program, caller.ownerKey(), targetOwnerKey);
        };
    }

    private static boolean isSubtype(Program program, @Nullable String subTypeKey, @Nullable String superTypeKey) {
        return subTypeKey != null
                && superTypeKey != null
                && program.supertypeClosure(subTypeKey).contains(superTypeKey);
    }

    private static boolean sameTopLevelType(Program program, @Nullable String typeKeyA, @Nullable String typeKeyB) {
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

    private static boolean hasConflictingExternalTypeOrigin(
            Program program, CloneCandidate candEntry, CloneCandidate dupEntry) {
        if (candEntry.unit().unitId().equals(dupEntry.unit().unitId())) {
            return false;
        }
        var o1 = candEntry.cloneFact().externalTypeOrigins();
        var o2 = dupEntry.cloneFact().externalTypeOrigins();
        if (o1.isEmpty() && o2.isEmpty()) {
            return false;
        }
        for (var e : o1.entrySet()) {
            var typeFq = e.getKey();
            if (program.declsByKey.containsKey(typeFq)) {
                continue;
            }
            var otherOrigin = o2.get(typeFq);
            if (!e.getValue().equals(otherOrigin)) {
                return true;
            }
        }
        for (var e : o2.entrySet()) {
            var typeFq = e.getKey();
            if (program.declsByKey.containsKey(typeFq)) {
                continue;
            }
            if (!o1.containsKey(typeFq)) {
                return true;
            }
        }
        return false;
    }
}

package io.pfaulabs.jakiri.rules.clones;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Reach;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports production methods whose normalized, symbol-resolved AST bodies are identical to another
 * method once local variable and parameter names are alpha-renamed.
 */
@UtilityClass
public final class SemanticCloneRule {
    private static final Set<String> PLAIN_ANNOTATIONS = Set.of(
            "SuppressWarnings",
            "SafeVarargs",
            "Nullable",
            "CheckForNull",
            "NonNull",
            "Nonnull",
            "NotNull",
            "Deprecated");
    private static final int MIN_STATEMENTS = 3;
    private static final int MIN_NODES = 14;
    /** One or two statements have to hold this much code instead. */
    private static final int MIN_DENSE_WEIGHT = 16;

    private static final int MIN_DENSE_LOGIC = 3;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        // Short helpers take part too: the methods that call copies of them are copies themselves.
        var duplicateGroups = ExactCopies.find(Code.of(program)).stream()
                .filter(group -> isWorthSharing(group.getFirst()))
                .toList();
        if (duplicateGroups.isEmpty()) {
            return List.of();
        }
        var reach = new Reach(program);

        var findings = new ArrayList<Finding.Item>();
        for (var group : duplicateGroups) {
            group.sort(Comparator.comparing((Code c) -> isDeprecated(program, c.decl()))
                    .thenComparing(c -> !program.isExternalApi(c.entry))
                    .thenComparingInt(c -> -Program.visibilityRank(c.decl().visibility()))
                    .thenComparingInt(c -> -reach.dependents(c.entry.unit()))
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
                var fix = buildFixMessage(program, reach, dupCandidate, canonCandidate);
                findings.add(Finding.Item.builder()
                        .rule(rule)
                        .key(dup.key())
                        .message("`" + dup.fqName() + "` repeats the logic of `" + canonical.fqName() + "` in "
                                + canonical.pos().file())
                        .pos(dup.pos())
                        .evidence(List.of(
                                "with locals renamed, the parameters and body match `" + canonical.fqName()
                                        + "` at " + where + " ("
                                        + dupCandidate.statements()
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

    private static @Nullable Code findCompatibleCanonical(
            Program program, Code dupEntry, List<Code> group, int dupIdx) {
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

    private static boolean restoresAnyAncestorInGroup(Program program, DeclFact dup, List<Code> group) {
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

    static boolean isSiblingOverridePair(DeclFact a, DeclFact b) {
        return !a.overriddenKeys().contains(b.key())
                && !b.overriddenKeys().contains(a.key())
                && !Collections.disjoint(a.overriddenKeys(), b.overriddenKeys());
    }

    private static String buildFixMessage(Program program, Reach reach, Code dupCode, Code canonCode) {
        var dupEntry = dupCode.entry;
        var canonEntry = canonCode.entry;
        var dup = dupEntry.decl();
        var canonical = canonEntry.decl();
        var unitReachable = reach.canUse(dupEntry.unit(), canonEntry.unit());
        if (!unitReachable) {
            return "extract shared logic from `" + dup.fqName() + "` and `" + canonical.fqName()
                    + "` into a shared helper in a shared module";
        }
        if (dup.overriddenKeys().contains(canonical.key())) {
            return "remove the override `" + dup.fqName() + "`, which does what `" + canonical.fqName() + "` does";
        }
        if (canonical.overriddenKeys().contains(dup.key())) {
            return "remove the override `" + canonical.fqName() + "`, which does what `" + dup.fqName() + "` does";
        }
        if (dup.isOverride()
                || program.isInheritedOverride(dup.key())
                || dupCode.isOverridden()
                || canonCode.isOverridden()
                || hasMeaning(dup.annotations())
                || hasMeaning(canonical.annotations())
                || !reach.canCall(dup, canonical)) {
            return "extract shared logic from `" + dup.fqName() + "` and `" + canonical.fqName()
                    + "` into a shared helper";
        }
        if (program.isExternalApi(dupEntry)) {
            return "delegate `" + dup.fqName() + "` to `" + canonical.fqName() + "` to preserve the public API";
        }
        return "call `" + canonical.fqName() + "` instead and remove `" + dup.name() + "`";
    }

    /** A framework may look for the annotation or act on it, so the method has to stay what it is. */
    private static boolean hasMeaning(List<AnnotationFact> annotations) {
        return annotations.stream().anyMatch(a -> !PLAIN_ANNOTATIONS.contains(a.simpleName()));
    }

    static boolean isDeprecated(Program program, DeclFact d) {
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

    static boolean hasConflictingExternalTypeOrigin(Program program, Code candEntry, Code dupEntry) {
        if (candEntry.entry.unit().unitId().equals(dupEntry.entry.unit().unitId())) {
            return false;
        }
        var o1 = candEntry.fact().externalTypeOrigins();
        var o2 = dupEntry.fact().externalTypeOrigins();
        var types = new TreeSet<>(o1.keySet());
        types.addAll(o2.keySet());
        return types.stream()
                .anyMatch(type -> !program.declsByKey.containsKey(type) && !Objects.equals(o1.get(type), o2.get(type)));
    }

    private static boolean isWorthSharing(Code code) {
        return code.statements() >= MIN_STATEMENTS
                ? code.count() >= MIN_NODES
                : code.weight(Code.ROOT) >= MIN_DENSE_WEIGHT && code.logic(Code.ROOT) >= MIN_DENSE_LOGIC;
    }
}

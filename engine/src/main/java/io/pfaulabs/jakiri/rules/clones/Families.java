package io.pfaulabs.jakiri.rules.clones;

import io.pfaulabs.jakiri.rules.clones.Difference.Need;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/** Groups of methods that are the same but for a few places, so that one method with parameters can replace them. */
@UtilityClass
final class Families {
    private static final int MIN_WEIGHT = 14;
    private static final int MIN_LOGIC = 5;

    /** Two copies need this much shared code for each point of cost. Three or more save more, and so need less. */
    private static final int PAIR_WEIGHT_PER_COST = 6;

    private static final int GROUP_WEIGHT_PER_COST = 4;
    /** The code that goes away when the copies become calls. */
    private static final int MIN_GAIN = 6;

    static final int MAX_PARAMETERS = 7;

    /** A method and what it has where the first of its family has something else. */
    record Member(Code code, List<Difference> differences, int weight, boolean reordersParameters) {}

    /** @param first the method that the others are compared with */
    record Family(Code first, List<Member> others) {
        List<Code> codes() {
            var codes = new ArrayList<Code>();
            codes.add(first);
            others.forEach(other -> codes.add(other.code));
            return codes;
        }

        int weight() {
            return others.stream().mapToInt(Member::weight).min().orElse(0);
        }
    }

    static List<Family> find(List<Code[]> pairs, Predicate<List<Code>> mayShare) {
        var near = new TreeMap<Code, TreeSet<Code>>();
        for (var pair : pairs) {
            var member = compare(pair[0], pair[1]);
            if (isLike(pair[0], member) && mayShare.test(List.of(pair[0], pair[1]))) {
                near.computeIfAbsent(pair[0], k -> new TreeSet<>()).add(pair[1]);
                near.computeIfAbsent(pair[1], k -> new TreeSet<>()).add(pair[0]);
            }
        }
        var families = new ArrayList<Family>();
        while (!near.isEmpty()) {
            // The method with the most look-alikes stands for its group.
            var center = near.entrySet().stream()
                    .max(Comparator.comparingInt((Map.Entry<Code, TreeSet<Code>> e) ->
                                    e.getValue().size())
                            .thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
                    .orElseThrow()
                    .getKey();
            var family = gather(center, near.getOrDefault(center, new TreeSet<>()), mayShare);
            var done = family == null ? List.of(center) : family.codes();
            if (family != null) {
                families.add(family);
            }
            done.forEach(near::remove);
            near.values().forEach(others -> done.forEach(others::remove));
            near.values().removeIf(TreeSet::isEmpty);
        }
        return families;
    }

    private static Member compare(Code a, Code b) {
        var comparison = new Comparison(a, b);
        comparison.compareMethods();
        return new Member(
                b,
                comparison.logic() < MIN_LOGIC ? IMPOSSIBLE : comparison.differences(),
                comparison.weight(),
                comparison.reordersParameters());
    }

    private static final List<Difference> IMPOSSIBLE =
            List.of(new Difference(Need.IMPOSSIBLE, Difference.NONE, Difference.NONE));

    private static boolean isLike(Code a, Member b) {
        var larger = Math.max(a.weight(Code.ROOT), b.code.weight(Code.ROOT));
        return b.weight >= MIN_WEIGHT
                && b.weight * 4 >= larger * 3
                && b.weight >= GROUP_WEIGHT_PER_COST * Difference.cost(b.differences);
    }

    /** The method with as many of the others as one list of parameters serves. */
    private static @Nullable Family gather(Code first, Set<Code> others, Predicate<List<Code>> mayShare) {
        var members = others.stream()
                .map(other -> compare(first, other))
                .filter(member -> isLike(first, member))
                .sorted(Comparator.comparingInt((Member m) -> Difference.cost(m.differences))
                        .thenComparing(Member::code))
                .toList();
        var family = new Family(first, List.of());
        for (var member : members) {
            var kept = new ArrayList<>(family.others);
            kept.add(member);
            var larger = new Family(first, kept);
            if (mayShare.test(larger.codes())
                    && larger.weight() >= GROUP_WEIGHT_PER_COST * Difference.cost(places(larger))
                    && parameters(larger) <= MAX_PARAMETERS) {
                family = larger;
            }
        }
        var copies = family.others.size();
        var perCost = copies > 1 ? GROUP_WEIGHT_PER_COST : PAIR_WEIGHT_PER_COST;
        var call = 1 + parameters(family);
        return copies > 0
                        && family.weight() >= perCost * Difference.cost(places(family))
                        && copies * family.weight() >= (copies + 1) * call + MIN_GAIN
                ? family
                : null;
    }

    private static int parameters(Family family) {
        return family.first.decl().params().size()
                + (int) places(family).stream()
                        .filter(d -> d.need() != Need.TYPE)
                        .count();
    }

    private record Place(int first, int member, int extra, boolean isType) implements Comparable<Place> {
        @Override
        public int compareTo(Place other) {
            return Comparator.comparingInt(Place::first)
                    .thenComparingInt(Place::member)
                    .thenComparingInt(Place::extra)
                    .thenComparing(Place::isType)
                    .compare(this, other);
        }
    }

    /** The places of the first method where any other differs, once each, with the largest need. */
    static List<Difference> places(Family family) {
        var places = new TreeMap<Place, Difference>();
        for (var i = 0; i < family.others.size(); i++) {
            for (var difference : family.others.get(i).differences) {
                // Steps that the first method lacks are apart from each other.
                var isExtra = difference.a() == Difference.NONE;
                var place = new Place(
                        difference.a(), isExtra ? i : 0, isExtra ? difference.b() : 0, difference.need() == Need.TYPE);
                places.merge(place, difference, (x, y) -> x.need().cost >= y.need().cost ? x : y);
            }
        }
        return List.copyOf(places.values());
    }
}

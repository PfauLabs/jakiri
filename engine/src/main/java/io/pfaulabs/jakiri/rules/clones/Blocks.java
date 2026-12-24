package io.pfaulabs.jakiri.rules.clones;

import io.pfaulabs.jakiri.rules.clones.Difference.Need;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/** Finds runs of statements that two methods share and that a method of their own could hold. */
@UtilityClass
final class Blocks {
    private static final int MIN_WEIGHT = 24;
    private static final int MIN_LOGIC = 9;
    private static final int MIN_STATEMENTS = 2;
    /** The code that a run has to share for each point of cost. */
    private static final int WEIGHT_PER_COST = 5;

    /** Statements of one method. */
    record Place(Code code, int first, int last) implements Comparable<Place> {
        int line() {
            return code.node(first).line();
        }

        int endLine() {
            return code.node(last).endLine();
        }

        int lines() {
            return endLine() - line() + 1;
        }

        boolean overlaps(Place other) {
            return code.equals(other.code) && first < other.code.end(other.last) && other.first < code.end(last);
        }

        @Override
        public int compareTo(Place other) {
            return Comparator.comparing(Place::code)
                    .thenComparingInt(Place::first)
                    .thenComparingInt(Place::last)
                    .compare(this, other);
        }
    }

    /** @param inputs how many locals the statements take from the code around them */
    record Run(Place a, Place b, int weight, int inputs, Set<Integer> outputs, List<Difference> differences) {
        int gain() {
            return weight - WEIGHT_PER_COST * cost();
        }

        /** One method serves these statements and those of the other runs. */
        private boolean fits(List<Run> others) {
            var places = new TreeSet<Integer>();
            var results = new TreeSet<>(outputs);
            differences.forEach(d -> places.add(d.a()));
            for (var other : others) {
                other.differences.forEach(d -> places.add(d.a()));
                results.addAll(other.outputs);
            }
            return inputs + places.size() <= Families.MAX_PARAMETERS && results.size() <= 1;
        }

        private int cost() {
            return Difference.cost(differences) + inputs + 2 * outputs.size();
        }
    }

    /**
     * The same statements in two or more methods.
     *
     * @param runs the statements of the first method against those of each other one, the best first
     * @param parts places in further methods that have some of the statements
     */
    record Cluster(List<Run> runs, List<Place> parts) {
        Place first() {
            return runs.getFirst().a;
        }

        List<Code> codes() {
            var codes = new ArrayList<Code>();
            codes.add(first().code);
            runs.forEach(run -> codes.add(run.b.code));
            return codes;
        }

        private boolean has(Place place) {
            return first().overlaps(place)
                    || runs.stream().anyMatch(run -> run.b.overlaps(place))
                    || parts.stream().anyMatch(part -> part.overlaps(place));
        }
    }

    /** Joins the runs that are about the same code, so that each piece of code is in one finding. */
    static List<Cluster> cluster(List<Run> runs, Predicate<List<Code>> mayShare) {
        var clusters = new ArrayList<Cluster>();
        var byGain = runs.stream()
                .sorted(Comparator.comparingInt((Run run) -> -run.gain())
                        .thenComparing(Run::a)
                        .thenComparing(Run::b))
                .toList();
        for (var run : byGain) {
            var known = clusters.stream()
                    .filter(cluster -> cluster.has(run.a) || cluster.has(run.b))
                    .findFirst();
            if (known.isEmpty()) {
                clusters.add(new Cluster(new ArrayList<>(List.of(run)), new ArrayList<>()));
                continue;
            }
            var cluster = known.get();
            var first = cluster.first();
            var other = first.overlaps(run.a) ? run.b : run.a;
            if (cluster.has(other)) {
                continue;
            }
            var more = rerun(first, first.overlaps(run.a) ? run.a : run.b, other);
            var codes = cluster.codes();
            codes.add(other.code);
            if (more != null && more.fits(cluster.runs) && mayShare.test(codes)) {
                cluster.runs.add(more);
            } else {
                cluster.parts.add(other);
            }
        }
        return clusters;
    }

    /** The statements of {@code first} against those in the other method, where {@code from} is known to be {@code to}. */
    private static @Nullable Run rerun(Place first, Place from, Place to) {
        var ours = first.code.kids(first.code.parent(first.first));
        var theirs = to.code.kids(to.code.parent(to.first));
        var start = ours.indexOf(first.first);
        var end = ours.indexOf(first.last) + 1;
        var shift = theirs.indexOf(to.first) - ours.indexOf(from.first);
        return !ours.contains(from.first) || start + shift < 0 || end + shift > theirs.size()
                ? null
                : best(
                        first.code,
                        to.code,
                        ours.subList(start, end),
                        theirs.subList(start + shift, end + shift),
                        end - start);
    }

    /** The run that brings the most. */
    static @Nullable Run find(Code a, Code b) {
        Run best = null;
        for (var x = a.body(); x < a.count(); x++) {
            if (!isWorthLooking(a, x)) {
                continue;
            }
            for (var y = b.body(); y < b.count(); y++) {
                if (isWorthLooking(b, y)) {
                    var run = best(a, b, a.kids(x), b.kids(y));
                    if (run != null && (best == null || run.gain() > best.gain())) {
                        best = run;
                    }
                }
            }
        }
        return best;
    }

    private static boolean isWorthLooking(Code code, int at) {
        return code.kind(at).equals("BLOCK")
                && code.kids(at).size() >= MIN_STATEMENTS
                && code.weight(at) >= MIN_WEIGHT
                && code.logic(at) >= MIN_LOGIC;
    }

    private static @Nullable Run best(Code a, Code b, List<Integer> xs, List<Integer> ys) {
        var estimate = new Comparison(a, b);
        Run best = null;
        for (var i = 0; i < xs.size(); i++) {
            for (var j = 0; j < ys.size(); j++) {
                if (i > 0 && j > 0 && estimate.isAlike(xs.get(i - 1), ys.get(j - 1))) {
                    continue; // inside a run that has been tried
                }
                var length = 0;
                while (i + length < xs.size()
                        && j + length < ys.size()
                        && estimate.isAlike(xs.get(i + length), ys.get(j + length))) {
                    length++;
                }
                var left =
                        xs.subList(i, i + length).stream().mapToInt(a::weight).sum();
                for (var from = 0; from < length && left > (best == null ? 0 : best.gain()); from++) {
                    var run = best(
                            a, b, xs.subList(i + from, i + length), ys.subList(j + from, j + length), MIN_STATEMENTS);
                    if (run != null && (best == null || run.gain() > best.gain())) {
                        best = run;
                    }
                    left -= a.weight(xs.get(i + from));
                }
            }
        }
        return best;
    }

    /** The best run that starts with the first of the statements and has at least {@code minLength} of them. */
    private static @Nullable Run best(Code a, Code b, List<Integer> xs, List<Integer> ys, int minLength) {
        var comparison = new Comparison(a, b);
        Run best = null;
        for (var i = 0; i < xs.size() && !leaves(a, xs.get(i)) && !leaves(b, ys.get(i)); i++) {
            comparison.compare(xs.get(i), ys.get(i));
            var differences = comparison.differences();
            // More statements never make these fewer.
            if (differences.size() > Families.MAX_PARAMETERS
                    || differences.stream().anyMatch(d -> d.need().cost > Need.FUNCTION.cost)) {
                break;
            }
            var gain = comparison.weight() - WEIGHT_PER_COST * Difference.cost(differences);
            if (gain < (best == null ? 0 : best.gain())
                    || i + 1 < minLength
                    || comparison.weight() < MIN_WEIGHT
                    || comparison.logic() < MIN_LOGIC) {
                continue;
            }
            var left = new Place(a, xs.getFirst(), xs.get(i));
            var right = new Place(b, ys.getFirst(), ys.get(i));
            // The method gives back one value, the same one to each.
            var outputs = outputs(left);
            outputs(right).forEach(local -> outputs.add(comparison.counterpart(local)));
            var run = new Run(left, right, comparison.weight(), inputs(left), outputs, differences);
            if (outputs.size() <= 1
                    && run.inputs + differences.size() <= Families.MAX_PARAMETERS
                    && run.gain() >= (best == null ? 0 : best.gain())) {
                best = run;
            }
        }
        return best;
    }

    /** The statement returns from the method, does not let the next one run, or jumps out of a loop around it. */
    private static boolean leaves(Code code, int statement) {
        return code.has(statement, "RETURN")
                || code.has(statement, "YIELD")
                || code.endsWithJump(statement)
                || jumpsOut(code, statement);
    }

    private static boolean jumpsOut(Code code, int statement) {
        for (var at = statement; at < code.end(statement); at++) {
            var kind = code.kind(at);
            if (!kind.equals("BREAK") && !kind.equals("CONTINUE")) {
                continue;
            }
            var isInside = false;
            for (var above = at; above != statement; above = code.parent(above)) {
                isInside |= isTarget(code.kind(code.parent(above)), kind);
            }
            if (!isInside || !code.node(at).label().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTarget(String kind, String jump) {
        return kind.endsWith("_LOOP") || (kind.equals("SWITCH") && jump.equals("BREAK"));
    }

    /** The locals that the statements set for the code after them, or for the next round of a loop around them. */
    private static Set<Integer> outputs(Place place) {
        var code = place.code;
        var end = code.end(place.last);
        var outputs = new TreeSet<Integer>();
        for (var at = place.first; at < end; at++) {
            if (!code.isLocal(at)) {
                continue;
            }
            var local = code.node(at).local();
            var isDeclared = code.kind(at).equals("VARIABLE");
            if ((isDeclared && isUsed(code, end, code.count(), local))
                    || (code.isWritten(at) && !isDeclaredIn(code, place.first, end, local))) {
                outputs.add(local);
            }
        }
        return outputs;
    }

    private static int inputs(Place place) {
        var code = place.code;
        var end = code.end(place.last);
        var inputs = new TreeSet<Integer>();
        for (var at = place.first; at < end; at++) {
            if (code.isLocal(at)
                    && !isDeclaredIn(code, place.first, end, code.node(at).local())) {
                inputs.add(code.node(at).local());
            }
        }
        return inputs.size();
    }

    private static boolean isDeclaredIn(Code code, int first, int end, int local) {
        for (var at = first; at < end; at++) {
            if (code.node(at).local() == local && code.kind(at).equals("VARIABLE")) {
                return true;
            }
        }
        return false;
    }

    static boolean isUsed(Code code, int first, int end, int local) {
        for (var at = first; at < end; at++) {
            if (code.node(at).local() == local) {
                return true;
            }
        }
        return false;
    }
}

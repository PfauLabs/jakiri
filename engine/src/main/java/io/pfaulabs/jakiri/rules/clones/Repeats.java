package io.pfaulabs.jakiri.rules.clones;

import static io.pfaulabs.jakiri.rules.clones.Difference.NONE;

import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/** Finds code that writes out the body of a method which could be called instead. */
@UtilityClass
final class Repeats {
    private static final int MIN_WEIGHT = 14;
    private static final int MIN_LOGIC = 5;

    /**
     * @param first the first node that the call would replace
     * @param last the last statement that the call would replace, or the expression itself
     * @param arguments the node of the host for each parameter of the helper, by the number of the parameter
     */
    record Repeat(Code helper, Code host, int first, int last, Map<Integer, Integer> arguments) {}

    static boolean isWorthCalling(Code helper) {
        return helper.weight(Code.ROOT) >= MIN_WEIGHT
                && helper.logic(Code.ROOT) >= MIN_LOGIC
                && helper.fact().header().lock().isEmpty();
    }

    static @Nullable Repeat find(Code helper, Code host) {
        var ours = helper.kids(helper.body());
        int last = ours.getLast();
        var isReturn = helper.kind(last).equals("RETURN") && helper.node(last).size() > 1;
        for (var at = host.body(); at < host.count(); at++) {
            var repeat = isReturn && ours.size() == 1 ? expression(helper, host, last + 1, at) : null;
            if (repeat == null
                    && (ours.size() > 1 || !isReturn)
                    && host.kind(at).equals("BLOCK")) {
                repeat = inBlock(helper, host, ours, at);
                if (repeat == null && isReturn && ours.size() > 1 && helper.isLocal(last + 1)) {
                    repeat = inBlock(helper, host, ours.subList(0, ours.size() - 1), at);
                }
            }
            if (repeat != null) {
                return repeat;
            }
        }
        return null;
    }

    private static @Nullable Repeat expression(Code helper, Code host, int ours, int theirs) {
        var match = new Match(helper, host);
        return host.node(theirs).type().equals(helper.returnType())
                        && match.matches(ours, theirs)
                        && match.isComplete()
                        && !needsLocals(host, theirs, theirs, NONE)
                ? new Repeat(helper, host, theirs, theirs, match.arguments)
                : null;
    }

    private static @Nullable Repeat inBlock(Code helper, Code host, List<Integer> ours, int block) {
        var kids = host.kids(block);
        for (var from = 0; from + ours.size() <= kids.size(); from++) {
            var theirs = kids.subList(from, from + ours.size());
            var match = new Match(helper, host);
            if (statements(match, ours, theirs, block)) {
                return new Repeat(helper, host, theirs.getFirst(), theirs.getLast(), match.arguments);
            }
        }
        return null;
    }

    private static boolean statements(Match match, List<Integer> ours, List<Integer> theirs, int block) {
        var helper = match.helper;
        var host = match.host;
        for (var i = 0; i < ours.size() - 1; i++) {
            if (!match.matches(ours.get(i), theirs.get(i))) {
                return false;
            }
        }
        int ourLast = ours.getLast();
        var theirLast = theirs.getLast();
        var givesValue =
                helper.kind(ourLast).equals("RETURN") && helper.node(ourLast).size() > 1;
        var isTail = theirLast.equals(host.kids(block).getLast()) && host.isLastThing(block);
        // An early return of the helper would only leave the helper, unless nothing comes after the call.
        var returnsEarly = ours.stream().anyMatch(at -> !(givesValue && at == ourLast) && helper.has(at, "RETURN"));
        if (returnsEarly && !(isTail && host.returnType().equals(helper.returnType()))) {
            return false;
        }
        if (!givesValue) {
            // The helper may go on to return a local, which the host has under a name of its own.
            int result = helper.kids(helper.body()).getLast();
            var isCutOff = result != ourLast;
            if (isCutOff && !helper.node(result + 1).type().equals(helper.returnType())) {
                return false;
            }
            var local = isCutOff ? match.hostLocal(helper.node(result + 1).local(), ourLast, theirLast) : NONE;
            return (!isCutOff || local != NONE)
                    && (isCutOff || match.matches(ourLast, theirLast))
                    && match.isComplete()
                    && !helper.endsWithJump(ourLast)
                    && !needsLocals(host, theirs.getFirst(), theirLast, local);
        }
        var value = result(host, theirLast);
        var isReturned = host.kind(theirLast).equals("RETURN");
        return value != NONE
                && (!returnsEarly || isReturned)
                && host.node(value).type().equals(helper.returnType())
                && match.matches(ourLast + 1, value)
                && match.isComplete()
                && !needsLocals(host, theirs.getFirst(), value, NONE);
    }

    /** The value that a statement returns, declares or assigns. */
    private static int result(Code code, int statement) {
        var kids = code.kids(statement);
        if (kids.isEmpty()) {
            return NONE;
        }
        int first = kids.getFirst();
        return switch (code.kind(statement)) {
            case "RETURN", "VARIABLE" -> first;
            case "EXPRESSION_STATEMENT" ->
                code.kind(first).equals("ASSIGNMENT") && code.logic(first + 1) == 0
                        ? code.kids(first).getLast()
                        : NONE;
            default -> NONE;
        };
    }

    /** The code around the nodes from {@code first} to {@code last} uses a local that they declare or change. */
    private static boolean needsLocals(Code host, int first, int last, int except) {
        var end = host.end(last);
        for (var at = first; at < end; at++) {
            var local = host.node(at).local();
            if (host.kind(at).equals("VARIABLE")
                    && local != except
                    && host.parent(last) != at
                    && (Blocks.isUsed(host, end, host.count(), local) || isTarget(host, last, local))) {
                return true;
            }
        }
        return false;
    }

    /** The statement assigns the value to something that needs the local. */
    private static boolean isTarget(Code host, int value, int local) {
        var above = host.parent(value);
        return host.kind(above).equals("ASSIGNMENT") && Blocks.isUsed(host, above, value, local);
    }

    /** Compares the code of the helper with that of the host, which may have any fixed value for a parameter. */
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class Match {
        /** Of these only the first part surely runs, and once. */
        private static final Set<String> MAY_STOP = Set.of(
                "IF", "SWITCH", "SWITCH_EXPRESSION", "CONDITIONAL_EXPRESSION", "CONDITIONAL_AND", "CONDITIONAL_OR");

        /** Code in these runs never, often, or under a lock or a handler. */
        private static final Set<String> RUNS_APART = Set.of(
                "LAMBDA_EXPRESSION",
                "CLASS",
                "FOR_LOOP",
                "WHILE_LOOP",
                "DO_WHILE_LOOP",
                "TRY",
                "CATCH",
                "CASE",
                "SYNCHRONIZED");

        private final Code helper;
        private final Code host;
        private final Map<Integer, Integer> locals = new HashMap<>();
        private final Map<Integer, Integer> hostLocals = new HashMap<>();
        private final Map<Integer, Integer> arguments = new TreeMap<>();

        /** The code says what to pass for every parameter. */
        boolean isComplete() {
            return arguments.size() == helper.decl().params().size();
        }

        /** The local of the host for that of the helper, after the last statements are compared too. */
        int hostLocal(int local, int ourLast, int theirLast) {
            return matches(ourLast, theirLast) && !helper.isParameter(local) ? locals.getOrDefault(local, NONE) : NONE;
        }

        boolean matches(int ours, int theirs) {
            var our = helper.node(ours);
            var their = host.node(theirs);
            if (helper.isLocal(ours) && helper.isParameter(our.local())) {
                return bind(ours, theirs);
            }
            if (!our.kind().equals(their.kind()) || helper.isLocal(ours) != host.isLocal(theirs)) {
                return false;
            }
            var isSameType = our.type().equals(their.type());
            if (helper.isLocal(ours)) {
                if (!isSameType
                        || locals.computeIfAbsent(our.local(), k -> their.local()) != their.local()
                        || hostLocals.computeIfAbsent(their.local(), k -> our.local()) != our.local()) {
                    return false;
                }
            } else if (!helper.label(ours).equals(host.label(theirs))
                    || (our.kind().equals("METHOD_INVOCATION") && !isSameType)) {
                return false;
            }
            var ourKids = helper.kids(ours);
            var theirKids = host.kids(theirs);
            if (ourKids.size() != theirKids.size()) {
                return false;
            }
            for (var i = 0; i < ourKids.size(); i++) {
                if (!matches(ourKids.get(i), theirKids.get(i))) {
                    return false;
                }
            }
            return true;
        }

        private boolean bind(int ours, int theirs) {
            var parameter = helper.node(ours).local();
            var type = host.node(theirs).type();
            if (helper.isWritten(ours)
                    || host.isWritten(theirs)
                    || !(type.equals(helper.node(ours).type())
                            || host.kind(theirs).equals("NULL_LITERAL"))
                    || !(isSteady(theirs) || (isFirstAndOnlyUse(ours) && !usesCopiedLocal(theirs)))) {
                return false;
            }
            var known = arguments.putIfAbsent(parameter, theirs);
            return known == null || host.tokens(known).equals(host.tokens(theirs));
        }

        /** The host has the value before the code, and the code does not change it. */
        private boolean isSteady(int at) {
            return host.isFixed(at)
                    || (host.isLocal(at)
                            && !hostLocals.containsKey(host.node(at).local())
                            && !host.writes(host.node(at).local()));
        }

        /** The expression needs a local that the call would take away. */
        private boolean usesCopiedLocal(int at) {
            for (var i = at; i < host.end(at); i++) {
                if (host.isLocal(i) && hostLocals.containsKey(host.node(i).local())) {
                    return true;
                }
            }
            return false;
        }

        /** The helper starts with the parameter and needs it once, so any expression has the same time to run. */
        private boolean isFirstAndOnlyUse(int use) {
            var isAbove = new TreeSet<Integer>();
            for (var at = use; at != helper.body(); at = helper.parent(at)) {
                var above = helper.parent(at);
                var kind = helper.kind(above);
                var place = helper.kids(above).indexOf(at);
                if (RUNS_APART.contains(kind)
                        || (MAY_STOP.contains(kind) && place != 0)
                        || (kind.equals("ENHANCED_FOR_LOOP") && place != 1)) {
                    return false;
                }
                isAbove.add(above);
            }
            for (var at = helper.body(); at < use; at++) {
                if (!isAbove.contains(at) && !helper.kind(at).equals("VARIABLE") && !helper.isFixed(at)) {
                    return false;
                }
            }
            return !Blocks.isUsed(
                    helper, use + 1, helper.count(), helper.node(use).local());
        }
    }
}

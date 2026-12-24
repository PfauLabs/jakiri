package io.pfaulabs.jakiri.rules.clones;

import static io.pfaulabs.jakiri.rules.clones.Difference.NONE;

import io.pfaulabs.jakiri.rules.clones.Difference.Need;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

/** Lines up two pieces of code in the order they are written, and collects what they share and where they differ. */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
@Accessors(fluent = true)
final class Comparison {
    private static final Set<String> PRIMITIVES =
            Set.of("boolean", "byte", "short", "int", "long", "char", "float", "double", "void");

    private final Code a;
    private final Code b;
    private final Map<Integer, Integer> localsOfA = new HashMap<>();
    private final Map<Integer, Integer> localsOfB = new HashMap<>();
    private final Map<Long, Integer> estimates;
    private final Set<List<String>> known = new HashSet<>();
    private final List<Difference> differences = new ArrayList<>();
    /** How many nodes the pieces have in common. */
    @Getter(AccessLevel.PACKAGE)
    private int weight;

    private boolean areWhole;

    @Getter(AccessLevel.PACKAGE)
    private int logic;

    /** Each difference once, however often the code repeats it. */
    List<Difference> differences() {
        return List.copyOf(differences);
    }

    Comparison(Code a, Code b) {
        this(a, b, new HashMap<>());
    }

    /** Compares whole methods. Parameters belong together that the code uses in the same places. */
    void compareMethods() {
        areWhole = true;
        differInType(
                Code.ROOT,
                Code.ROOT,
                a.node(Code.ROOT).type(),
                b.node(Code.ROOT).type());
        compare(a.body(), b.body());
    }

    /** The local of the first piece that stands for this one of the second, or -1. */
    int counterpart(int localOfB) {
        return localsOfB.getOrDefault(localOfB, -1);
    }

    /** The methods take what belongs together in another order. */
    boolean reordersParameters() {
        var parameters = new TreeMap<>(localsOfA);
        parameters.keySet().removeIf(local -> !a.isParameter(local));
        var last = -1;
        for (var other : parameters.values()) {
            if (other < last) {
                return true;
            }
            last = other;
        }
        return false;
    }

    void compare(int x, int y) {
        var kind = a.kind(x);
        if (!kind.equals(b.kind(y))) {
            if (isBinary(a, x) && isBinary(b, y) && !isLazy(kind) && !isLazy(b.kind(y))) {
                add(Need.FUNCTION, x, y, List.of(kind, b.kind(y)));
                compareKids(x, y);
            } else {
                differ(x, y);
            }
            return;
        }
        if (a.isLocal(x) || b.isLocal(y)) {
            compareLocals(x, y);
            return;
        }
        var isSame = isSameLabel(x, y);
        switch (kind) {
            case "METHOD_INVOCATION", "NEW_CLASS" -> {
                if (a.kids(x).size() != b.kids(y).size() || isSuperCall(a, x) || isSuperCall(b, y)) {
                    if (isSame && a.kids(x).size() == b.kids(y).size()) {
                        match(x, y);
                    } else {
                        differ(x, y);
                    }
                } else if (isSame) {
                    if (!a.node(x).type().equals(b.node(y).type())) {
                        differInType(x, y, a.node(x).type(), b.node(y).type());
                    }
                    match(x, y);
                } else {
                    compareCalls(x, y);
                }
            }
            case "TYPE" -> {
                if (isSame) {
                    match(x, y);
                } else {
                    differInType(x, y, a.node(x).label(), b.node(y).label());
                }
            }
            default -> {
                if (isSame) {
                    match(x, y);
                } else if (isOwnMember(x, y) && !(a.isFixed(x) && b.isFixed(y))) {
                    add(a.changesMember(x) ? Need.OWN_STATE : Need.OWN_MEMBER, x, y, List.of(a.label(x), b.label(y)));
                } else {
                    differ(x, y);
                }
            }
        }
    }

    /** Another method with alike arguments, or another expression altogether: whatever takes less to share. */
    private void compareCalls(int x, int y) {
        var need = isOwnMember(x, y) ? Need.OWN_MEMBER : a.isLikeMember(x, b, y) ? Need.LIKE_MEMBER : Need.FUNCTION;
        var trial = new Comparison(a, b, estimates);
        trial.copy(this);
        trial.add(need, x, y, List.of(a.label(x), b.label(y)));
        trial.compareKids(x, y);
        if (Difference.cost(trial.differences) - Difference.cost(differences) <= Need.FUNCTION.cost) {
            copy(trial);
        } else {
            differ(x, y);
        }
    }

    private void copy(Comparison other) {
        areWhole = other.areWhole;
        weight = other.weight;
        logic = other.logic;
        localsOfA.putAll(other.localsOfA);
        localsOfB.putAll(other.localsOfB);
        known.addAll(other.known);
        differences.addAll(other.differences.subList(differences.size(), other.differences.size()));
    }

    /** Two classes have a field or method of the same name and type, and each uses its own. */
    private boolean isOwnMember(int x, int y) {
        return a.isOnThis(x)
                && b.isOnThis(y)
                && a.name(x).equals(b.name(y))
                && a.node(x).type().equals(b.node(y).type());
    }

    private boolean isSameLabel(int x, int y) {
        return a.label(x).equals(b.label(y)) || (areWhole && a.isRecursion(x) && b.isRecursion(y));
    }

    private void match(int x, int y) {
        // The superclass of the one is not that of the other.
        if (a.node(x).label().equals("super")
                && !Objects.equals(a.decl().ownerKey(), b.decl().ownerKey())) {
            add(Need.IMPOSSIBLE, x, y, List.of());
        }
        weight += a.weight(x) - a.kids(x).stream().mapToInt(a::weight).sum();
        logic += a.logic(x) - a.kids(x).stream().mapToInt(a::logic).sum();
        compareKids(x, y);
    }

    private void compareKids(int x, int y) {
        var mayHaveMore = Set.of("BLOCK", "IF").contains(a.kind(x));
        if (!mayHaveMore && a.kids(x).size() != b.kids(y).size()) {
            // No flag turns a catch or a case off.
            add(Need.IMPOSSIBLE, x, y, List.of());
            return;
        }
        compareLists(a.kids(x), b.kids(y), a.kind(x).equals("BLOCK"));
    }

    void compareLists(List<Integer> xs, List<Integer> ys, boolean areStatements) {
        if (!areStatements && xs.size() == ys.size()) {
            for (var i = 0; i < xs.size(); i++) {
                compare(xs.get(i), ys.get(i));
            }
            return;
        }
        var pairs = align(xs, ys);
        var i = 0;
        var j = 0;
        for (var pair : pairs) {
            addSteps(xs.subList(i, pair[0]), ys.subList(j, pair[1]));
            compare(xs.get(pair[0]), ys.get(pair[1]));
            i = pair[0] + 1;
            j = pair[1] + 1;
        }
        addSteps(xs.subList(i, xs.size()), ys.subList(j, ys.size()));
    }

    private void addSteps(List<Integer> onlyA, List<Integer> onlyB) {
        if (onlyA.size() == 1 && onlyB.size() == 1 && a.kind(onlyA.getFirst()).equals(b.kind(onlyB.getFirst()))) {
            compare(onlyA.getFirst(), onlyB.getFirst());
            return;
        }
        if (!onlyA.isEmpty()) {
            add(Need.STEP, onlyA.getFirst(), NONE, List.of("a" + onlyA.getFirst()));
        }
        if (!onlyB.isEmpty()) {
            add(Need.STEP, NONE, onlyB.getFirst(), List.of("b" + onlyB.getFirst()));
        }
    }

    private void compareLocals(int x, int y) {
        if (!a.isLocal(x) || !b.isLocal(y)) {
            differ(x, y);
            return;
        }
        var localA = a.node(x).local();
        var localB = b.node(y).local();
        var isNew = !localsOfA.containsKey(localA) && !localsOfB.containsKey(localB);
        if (isNew) {
            localsOfA.put(localA, localB);
            localsOfB.put(localB, localA);
            if (!a.node(x).type().equals(b.node(y).type())) {
                differInType(x, y, a.node(x).type(), b.node(y).type());
            }
        }
        if (Integer.valueOf(localB).equals(localsOfA.get(localA))) {
            match(x, y);
        } else {
            differ(x, y);
        }
    }

    /** One expression stands where the other has something else. */
    private void differ(int x, int y) {
        var typeA = a.node(x).type();
        var typeB = b.node(y).type();
        var isValue = !typeA.isEmpty() && !typeB.isEmpty();
        if (!isValue
                || changesLocal(a, x)
                || changesLocal(b, y)
                || a.kind(a.parent(x)).equals("CONSTANT_CASE_LABEL")
                || a.node(x).label().equals("super")) {
            add(Need.IMPOSSIBLE, x, y, List.of());
            return;
        }
        if (!isNull(typeA) && !isNull(typeB)) {
            differInType(x, y, typeA, typeB);
        }
        var key = new ArrayList<>(a.tokens(x));
        key.add("|");
        key.addAll(b.tokens(y));
        if (a.isFixed(x) && b.isFixed(y)) {
            add(Need.VALUE, x, y, key);
        } else if (a.isLocal(x) && b.isLocal(y)) {
            // Another variable of the shared code: no argument can stand for that.
            add(Need.IMPOSSIBLE, x, y, List.of());
        } else {
            add(Need.FUNCTION, x, y, key);
        }
    }

    /** The code changes a local, which a function that the caller passes cannot do. */
    private static boolean changesLocal(Code code, int at) {
        for (var i = at; i < code.end(at); i++) {
            if (code.isWritten(i) && (i == at || code.isLocal(i))) {
                return true;
            }
        }
        return false;
    }

    /** One type parameter serves {@code List<A>} and {@code A[]} against {@code List<B>} and {@code B[]}. */
    private void differInType(int x, int y, String typeA, String typeB) {
        var namesA =
                Code.TYPE_NAME.matcher(typeA).results().map(MatchResult::group).toList();
        var namesB =
                Code.TYPE_NAME.matcher(typeB).results().map(MatchResult::group).toList();
        var isSameShape = Code.TYPE_NAME
                .matcher(typeA)
                .replaceAll("T")
                .equals(Code.TYPE_NAME.matcher(typeB).replaceAll("T"));
        if (!isSameShape) {
            namesA = List.of(typeA);
            namesB = List.of(typeB);
        }
        for (var i = 0; i < namesA.size(); i++) {
            var nameA = namesA.get(i);
            var nameB = namesB.get(i);
            if (!nameA.equals(nameB)) {
                // Java forgets type parameters where the program asks for the type of an object.
                var isPossible =
                        !Set.of("INSTANCE_OF", "NEW_ARRAY", "UNION_TYPE").contains(a.kind(a.parent(x)))
                                && !a.kind(a.parent(a.parent(x))).equals("INSTANCE_OF")
                                && !a.kind(a.parent(x)).equals("CATCH")
                                && !PRIMITIVES.contains(elementType(nameA))
                                && !PRIMITIVES.contains(elementType(nameB));
                add(isPossible ? Need.TYPE : Need.IMPOSSIBLE, x, y, List.of(nameA, nameB));
            }
        }
    }

    private static String elementType(String type) {
        return type.replace("[]", "");
    }

    private static boolean isNull(String type) {
        return type.equals("null");
    }

    private void add(Need need, int x, int y, List<String> what) {
        var key = new ArrayList<>(what);
        key.add(need.name());
        if (known.add(key)) {
            differences.add(new Difference(need, x, y));
        }
    }

    /** {@code &&} and {@code ||} leave out the second operand, which no function of two values does. */
    private static boolean isLazy(String kind) {
        return kind.startsWith("CONDITIONAL_");
    }

    private static boolean isBinary(Code code, int at) {
        return Code.isOperator(code.kind(at)) && code.kids(at).size() == 2;
    }

    private static boolean isSuperCall(Code code, int call) {
        return code.node(call).size() > 1 && code.node(call + 1).label().equals("super");
    }

    /** The pairs of statements that belong together, by their places in the lists. */
    List<int[]> align(List<Integer> xs, List<Integer> ys) {
        var best = new int[xs.size() + 1][ys.size() + 1];
        for (var i = xs.size() - 1; i >= 0; i--) {
            for (var j = ys.size() - 1; j >= 0; j--) {
                var paired = isAlike(xs.get(i), ys.get(j)) ? estimate(xs.get(i), ys.get(j)) + best[i + 1][j + 1] : 0;
                best[i][j] = Math.max(paired, Math.max(best[i + 1][j], best[i][j + 1]));
            }
        }
        var pairs = new ArrayList<int[]>();
        var i = 0;
        var j = 0;
        while (i < xs.size() && j < ys.size() && best[i][j] > 0) {
            if (best[i][j] == best[i + 1][j]) {
                i++;
            } else if (best[i][j] == best[i][j + 1]) {
                j++;
            } else {
                pairs.add(new int[] {i++, j++});
            }
        }
        return pairs;
    }

    /** The two have more in common than not. */
    boolean isAlike(int x, int y) {
        return estimate(x, y)
                >= a.node(x).size()
                        + b.node(y).size()
                        - Math.min(a.node(x).size(), b.node(y).size());
    }

    /** Two points for each node that is the same in both, one if only its kind is. */
    private int estimate(int x, int y) {
        var key = ((long) x << 32) | y;
        var cached = estimates.get(key);
        if (cached != null) {
            return cached;
        }
        var result = 0;
        var isSameKind = a.kind(x).equals(b.kind(y));
        if (isSameKind || (isBinary(a, x) && isBinary(b, y))) {
            var isSame = isSameKind
                    && (a.isLocal(x) ? a.node(x).type().equals(b.node(y).type()) : isSameLabel(x, y));
            var xs = a.kids(x);
            var ys = b.kids(y);
            result = isSame ? 2 : 1;
            if (xs.size() == ys.size() && !a.kind(x).equals("BLOCK")) {
                for (var i = 0; i < xs.size(); i++) {
                    result += estimate(xs.get(i), ys.get(i));
                }
            } else {
                for (var pair : align(xs, ys)) {
                    result += estimate(xs.get(pair[0]), ys.get(pair[1]));
                }
            }
        }
        estimates.put(key, result);
        return result;
    }
}

package io.pfaulabs.jakiri.rules.clones;

import static io.pfaulabs.jakiri.semantic.CodeFact.NO_LOCAL;

import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.CodeFact;
import io.pfaulabs.jakiri.semantic.CodeFact.Node;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

/** The code of one method, with what the rules on repeated code ask about it. Nodes go by their index. */
@Accessors(fluent = true)
final class Code implements Comparable<Code> {
    static final int ROOT = 0;

    private static final int MAX_TEXT = 40;

    static final Pattern TYPE_NAME = Pattern.compile("[\\w.$]+");

    /** The label of a constant, which has its value: {@code MAX=int:40}. */
    private static final Pattern CONSTANT = Pattern.compile("\\w+=");

    /** What only holds other code together, and so does not count as code. */
    private static final Set<String> GLUE =
            Set.of("METHOD", "PARAMETER", "BLOCK", "EXPRESSION_STATEMENT", "TYPE", "THIS");

    private static final Set<String> LOGIC = Set.of(
            "METHOD_INVOCATION",
            "NEW_CLASS",
            "MEMBER_REFERENCE",
            "IF",
            "CONDITIONAL_EXPRESSION",
            "SWITCH",
            "SWITCH_EXPRESSION",
            "FOR_LOOP",
            "ENHANCED_FOR_LOOP",
            "WHILE_LOOP",
            "DO_WHILE_LOOP",
            "TRY",
            "THROW",
            "ARRAY_ACCESS",
            "INSTANCE_OF",
            "ASSIGNMENT");

    final DeclEntry entry;
    private final Program program;
    private final Map<String, String> originals;

    @Getter(AccessLevel.PACKAGE)
    private final CodeFact fact;

    @Getter(AccessLevel.PACKAGE)
    private final DeclFact decl;

    private final List<List<Integer>> kids;
    private final int[] parents;
    private @Nullable Set<String> projectTypes;
    private final int[] weights;
    private final int[] logic;

    private Code(Program program, DeclEntry entry, CodeFact fact, Map<String, String> originals) {
        this.program = program;
        this.originals = originals;
        this.entry = entry;
        this.decl = entry.decl();
        this.fact = fact;
        var count = fact.nodes().size();
        this.kids = new ArrayList<>(count);
        for (var at = 0; at < count; at++) {
            var ofNode = new ArrayList<Integer>();
            for (var kid = at + 1; kid < end(at); kid = end(kid)) {
                ofNode.add(kid);
            }
            kids.add(List.copyOf(ofNode));
        }
        this.parents = new int[count];
        this.weights = new int[count];
        this.logic = new int[count];
        for (var at = count - 1; at >= 0; at--) {
            var kind = kind(at);
            weights[at] += GLUE.contains(kind) ? 0 : 1;
            logic[at] += LOGIC.contains(kind) || isOperator(kind) ? 1 : 0;
            for (var kid : kids(at)) {
                parents[kid] = at;
                weights[at] += weights[kid];
                logic[at] += logic[kid];
            }
        }
    }

    /** The methods that people wrote and that run in production, in the order of the program. */
    static List<Code> of(Program program) {
        var codes = new ArrayList<Code>();
        var originals = new TreeMap<String, String>();
        for (var entry : program.prodDecls) {
            var decl = entry.decl();
            var body = decl.body();
            var fact = body == null || body.isMainMethod() ? null : body.code();
            if (fact != null
                    && decl.kind() == DeclKind.METHOD
                    && program.isLive(decl.key())
                    && !Program.isStandardObjectMethod(decl)) {
                codes.add(new Code(program, entry, fact, originals));
            }
        }
        return codes;
    }

    int count() {
        return fact.nodes().size();
    }

    Node node(int at) {
        return fact.nodes().get(at);
    }

    /** The label of the node, which is the same for calls of copies of one method. */
    String label(int at) {
        var label = node(at).label();
        return originals.getOrDefault(label, label);
    }

    /** The node calls this very method, so a copy of the whole method calls itself there. */
    boolean isRecursion(int at) {
        return node(at).label().equals(decl.key()) && !isOverridden();
    }

    /** A call may run other code than that of this method. */
    boolean isOverridden() {
        return !program.overridesBySuperKey.getOrDefault(decl.key(), Set.of()).isEmpty();
    }

    /**
     * Makes calls of this method count as calls of {@code original}. A method that a subclass can override may run
     * other code, so it stays what it is.
     *
     * @return whether that is news
     */
    boolean copies(Code original) {
        return (decl().isStatic() || decl().visibility() == Visibility.PRIVATE)
                && originals.putIfAbsent(decl().key(), original.decl().key()) == null;
    }

    String kind(int at) {
        return node(at).kind();
    }

    /** The index after the last node of the subtree. */
    int end(int at) {
        return at + node(at).size();
    }

    int parent(int at) {
        return parents[at];
    }

    List<Integer> kids(int at) {
        return kids.get(at);
    }

    int weight(int at) {
        return weights[at];
    }

    /** How much of the subtree calls, computes or decides something. */
    int logic(int at) {
        return logic[at];
    }

    int statements() {
        var count = 0;
        for (var at = 0; at < count(); at++) {
            if (isStatement(at)) {
                count++;
            }
        }
        return count;
    }

    private boolean isStatement(int at) {
        return switch (kind(at)) {
            case "EXPRESSION_STATEMENT",
                    "IF",
                    "FOR_LOOP",
                    "ENHANCED_FOR_LOOP",
                    "WHILE_LOOP",
                    "DO_WHILE_LOOP",
                    "RETURN",
                    "THROW",
                    "TRY",
                    "SWITCH",
                    "SYNCHRONIZED",
                    "BREAK",
                    "CONTINUE",
                    "YIELD",
                    "ASSERT" -> true;
            case "VARIABLE" ->
                kind(parent(at)).equals("BLOCK") || kind(parent(at)).equals("CASE");
            default -> false;
        };
    }

    static boolean isOperator(String kind) {
        return switch (kind) {
            case "PLUS",
                    "MINUS",
                    "MULTIPLY",
                    "DIVIDE",
                    "REMAINDER",
                    "LESS_THAN",
                    "GREATER_THAN",
                    "LESS_THAN_EQUAL",
                    "GREATER_THAN_EQUAL",
                    "EQUAL_TO",
                    "NOT_EQUAL_TO",
                    "CONDITIONAL_AND",
                    "CONDITIONAL_OR",
                    "AND",
                    "OR",
                    "XOR",
                    "LEFT_SHIFT",
                    "RIGHT_SHIFT",
                    "UNSIGNED_RIGHT_SHIFT",
                    "LOGICAL_COMPLEMENT",
                    "UNARY_MINUS",
                    "BITWISE_COMPLEMENT" -> true;
            default -> kind.endsWith("CREMENT") || kind.endsWith("_ASSIGNMENT");
        };
    }

    boolean isLocal(int at) {
        return node(at).local() != NO_LOCAL;
    }

    /** The block that is the body of the method. */
    int body() {
        return kids(ROOT).getLast();
    }

    boolean isParameter(int local) {
        return local < body() - 1;
    }

    /** Whether the subtree has a node of the kind outside of lambdas and classes in it. */
    boolean has(int at, String kind) {
        for (var i = at; i < end(at); i++) {
            if (kind(i).equals(kind)) {
                return true;
            }
            if (i > at && (kind(i).equals("LAMBDA_EXPRESSION") || kind(i).equals("CLASS"))) {
                i = end(i) - 1;
            }
        }
        return false;
    }

    String returnType() {
        return node(ROOT).type();
    }

    /** Nothing of the method runs after the block. */
    boolean isLastThing(int block) {
        for (var at = block; at != body(); at = parent(at)) {
            var above = parent(at);
            var isPlain = kind(above).equals("BLOCK") || kind(above).equals("IF");
            if (!isPlain || (kind(above).equals("BLOCK") && at != kids(above).getLast())) {
                return false;
            }
        }
        return true;
    }

    /** The other method is in a class that this one declares. */
    boolean contains(Code other) {
        return other.decl().pos().file().equals(decl.pos().file())
                && other.decl().pos().line() > node(ROOT).line()
                && other.decl().pos().line() < node(ROOT).endLine();
    }

    /** The code never reaches what comes after the statement. */
    boolean endsWithJump(int at) {
        return switch (kind(at)) {
            case "RETURN", "THROW" -> true;
            case "BLOCK" -> !kids(at).isEmpty() && endsWithJump(kids(at).getLast());
            case "IF" -> kids(at).size() == 3 && endsWithJump(kids(at).get(1)) && endsWithJump(kids(at).get(2));
            case "SYNCHRONIZED" -> endsWithJump(kids(at).getLast());
            default -> false;
        };
    }

    /** The type that a value in this place gets: that of the variable it is for, or its own. */
    String targetType(int at) {
        var above = parent(at);
        return kind(above).equals("VARIABLE") ? node(above).type() : node(at).type();
    }

    /** The keys of the types of the build that the code needs. */
    Set<String> projectTypes() {
        if (projectTypes == null) {
            var types = new TreeSet<String>();
            for (var node : fact.nodes()) {
                for (var text : List.of(node.type(), node.label())) {
                    TYPE_NAME
                            .matcher(text)
                            .results()
                            .map(MatchResult::group)
                            .filter(program::declaresType)
                            .forEach(types::add);
                }
            }
            projectTypes = types;
        }
        return projectTypes;
    }

    /** The node is a field or a call of a method that the code takes from its {@code this}. */
    boolean isOnThis(int at) {
        return node(at).size() > 1
                && node(at + 1).label().equals("this")
                && kind(at + 1).equals("THIS");
    }

    /** Two classes of the build have methods of the same name, called on an object: {@code order.getId()}. */
    boolean isLikeMember(int at, Code other, int otherAt) {
        return node(at).size() > 1
                && kind(at).equals("METHOD_INVOCATION")
                && other.kind(otherAt).equals("METHOD_INVOCATION")
                && name(at).equals(other.name(otherAt))
                && isProjectInstance(at)
                && other.isProjectInstance(otherAt);
    }

    private boolean isProjectInstance(int call) {
        var target = program.declsByKey.get(node(call).label());
        return target != null && !target.decl().isStatic();
    }

    /** The node is what an assignment, {@code ++} or {@code --} changes. */
    boolean isWritten(int at) {
        var above = kind(parent(at));
        return at == parent(at) + 1 && (above.endsWith("ASSIGNMENT") || above.endsWith("CREMENT"));
    }

    /** The method assigns the field that the node names, there or elsewhere. */
    boolean changesMember(int at) {
        var member = node(at).label();
        return IntStream.range(0, count()).anyMatch(i -> node(i).label().equals(member) && isWritten(i));
    }

    boolean writes(int local) {
        for (var at = 0; at < count(); at++) {
            if (node(at).local() == local && isWritten(at)) {
                return true;
            }
        }
        return false;
    }

    /**
     * An expression that has the same value wherever in the method it is computed: a literal, a constant, a final
     * field of the object itself, or a parameter that the method leaves alone.
     */
    boolean isFixed(int at) {
        var node = node(at);
        return switch (node.kind()) {
            case "IDENTIFIER" -> {
                if (isLocal(at)) {
                    yield isParameter(node.local()) && !writes(node.local());
                }
                yield (node.size() == 1 || isOnThis(at)) && isFinal(node.label(), node.size() == 1);
            }
            case "THIS", "CLASS_LITERAL" -> true;
            case "UNARY_MINUS" -> isFixed(at + 1);
            default -> isLiteral(at);
        };
    }

    private boolean isFinal(String member, boolean isStatic) {
        var field = program.declsByKey.get(member);
        // Constants have their value in the label, and libraries hardly show static fields that change.
        return field == null
                ? isStatic
                : field.decl().isFinal()
                        || field.decl().kind() == DeclKind.ENUM_CONSTANT
                        || field.decl().kind() == DeclKind.RECORD_COMPONENT;
    }

    /** The classes of the build whose members the code uses on {@code this}. A library class is an empty string. */
    Set<String> ownersOfThis(int first, int end) {
        var owners = new TreeSet<String>();
        for (var at = first; at < end; at++) {
            if (node(at).label().equals("this")
                    && isOnThis(parent(at))
                    && node(parent(at)).label().contains("#")) {
                var member = program.declsByKey.get(node(parent(at)).label());
                var owner = member == null ? null : member.decl().ownerKey();
                owners.add(owner == null ? "" : owner);
            }
        }
        return owners;
    }

    boolean isLiteral(int at) {
        return kind(at).endsWith("_LITERAL") && !kind(at).equals("CLASS_LITERAL");
    }

    /** The subtree as a comparable list, with locals by number. */
    List<String> tokens(int at) {
        var tokens = new ArrayList<String>();
        for (var i = at; i < end(at); i++) {
            tokens.add(kind(i) + ' ' + (isLocal(i) ? "$" + node(i).local() : label(i)));
        }
        return tokens;
    }

    /** The code of a short expression, or {@code fallback}. */
    String text(int at, String fallback) {
        var text = text(at);
        return text == null || text.length() > MAX_TEXT ? fallback : text;
    }

    private @Nullable String text(int at) {
        var node = node(at);
        var kids = kids(at);
        return switch (node.kind()) {
            case "STRING_LITERAL" -> {
                var value = escaped(node.label());
                yield '"' + (value.length() > MAX_TEXT - 3 ? value.substring(0, MAX_TEXT - 3) + "…" : value) + '"';
            }
            case "CHAR_LITERAL" -> "'" + escaped(node.label()) + "'";
            case "LONG_LITERAL" -> node.label() + "L";
            case "THIS" -> node.label();
            case "CLASS_LITERAL" -> Program.simpleName(node.label()) + ".class";
            case "TYPE" -> shortType(node.label());
            case "IDENTIFIER" -> {
                var receiver = kids.isEmpty() || node(at + 1).label().equals("this") ? "" : text(kids.getFirst());
                yield receiver == null ? null : (receiver.isEmpty() ? "" : receiver + '.') + name(at);
            }
            case "METHOD_INVOCATION", "NEW_CLASS" -> name(at);
            default -> isLiteral(at) ? node.label() : null;
        };
    }

    private static String escaped(String text) {
        return text.replace("\\", "\\\\")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
                .replace("\"", "\\\"");
    }

    /** The code of an argument, with receivers and arguments of its own. */
    String expression(int at) {
        var kids = kids(at);
        return switch (kind(at)) {
            case "METHOD_INVOCATION" -> {
                var target = program.declsByKey.get(node(at).label());
                var isStatic = target != null && target.decl().isStatic();
                var hasReceiver = !isStatic && !kids.isEmpty();
                var receiver = hasReceiver && !isOnThis(at) ? expression(kids.getFirst()) + "." : "";
                yield receiver + name(at) + "("
                        + kids.subList(hasReceiver ? 1 : 0, kids.size()).stream()
                                .map(this::expression)
                                .collect(Collectors.joining(", "))
                        + ")";
            }
            case "IDENTIFIER" ->
                isLocal(at) || kids.isEmpty() || isOnThis(at) ? name(at) : expression(kids.getFirst()) + "." + name(at);
            default -> text(at, "…");
        };
    }

    /** What the code calls the variable, member or type of the node. */
    String name(int at) {
        var node = node(at);
        if (node.kind().equals("NEW_CLASS")) {
            return "new " + shortType(node.type());
        }
        var label = node.label();
        if (CONSTANT.matcher(label).lookingAt()) {
            return label.substring(0, label.indexOf('='));
        }
        var from = label.indexOf('#') + 1;
        var to = label.indexOf('(', from);
        return label.substring(from, to < 0 ? label.length() : to);
    }

    /** The class of the member that the node names, or an empty string. */
    String owner(int at) {
        var label = node(at).label();
        return label.contains("#") && !CONSTANT.matcher(label).lookingAt()
                ? shortType(label.substring(0, label.indexOf('#')))
                : "";
    }

    static String shortType(String type) {
        return type.replaceAll("[\\w.]+#", "").replaceAll("\\b[a-z]\\w*(\\.[a-z]\\w*)*\\.(?=[A-Z])", "");
    }

    @Override
    public int compareTo(Code other) {
        return decl().pos().compareTo(other.decl().pos());
    }

    @Override
    public boolean equals(Object other) {
        // Two modules may have a class of the same name.
        return other instanceof Code code && code.decl().pos().equals(decl().pos());
    }

    @Override
    public int hashCode() {
        return decl().pos().hashCode();
    }

    @Override
    public String toString() {
        return decl().fqName();
    }
}

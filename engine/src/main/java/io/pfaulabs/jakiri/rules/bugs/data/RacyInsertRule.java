package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Loop;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports requests that look whether a row exists and then insert it, although no unique key stops two at once.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class RacyInsertRule {
    private static final int MAX_CALLS = 2;
    private static final Pattern LOOK = Pattern.compile("(?:exists|find|get|count)(?:First|One)?By([A-Z]\\w*)");
    private static final Pattern SAVE = Pattern.compile("save|saveAndFlush");
    /// The same comparisons with the sides changed.
    private static final Map<String, String> MIRRORED = Map.of(">", "<", "<", ">", ">=", "<=", "<=", ">=");
    private static final Pattern HINT = Pattern.compile("(?:IgnoreCase|Is|Equals)$");
    private static final Pattern MADE_BY_HIBERNATE = Pattern.compile("(?i)update|create|create-drop");

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new RacyInsertRule(program, program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            if (check.flow.components().runsPerRequest(method)) {
                for (var at = 0; at < method.code().size(); at++) {
                    var finding = check.check(method, at);
                    if (finding != null) {
                        findings.add(finding);
                    }
                }
            }
        }
        return findings;
    }

    private Finding.@Nullable Item check(Method method, int at) {
        var look = method.code().get(at);
        var condition = LOOK.matcher(look.name());
        if (look.op() != Op.CALL || !condition.matches() || !isRepository(look.receiverType())) {
            return null;
        }
        var insert = insertIfAbsent(method, at);
        var entity = insert == null ? null : entity(insert);
        if (insert == null || entity == null || isLocked(method, look)) {
            return null;
        }
        var columns = columns(entity, condition.group(1));
        var table = table(entity);
        return columns == null || !isWithoutKey(entity, table, columns)
                ? null
                : finding(method, look, insert, table, columns);
    }

    private boolean isRepository(String type) {
        return flow.program().supertypes(type).contains("org.springframework.data.repository.Repository");
    }

    /// An insert, and the method that it is in.
    private record Insert(Method method, Instruction call) {}

    /// What inserts a row only if the look at `at` has found none, or null.
    private @Nullable Insert insertIfAbsent(Method method, int at) {
        var look = method.code().get(at);
        var answers = Loop.dependents(method, look.to(), at, method.code().size());
        for (var i = at + 1; i < method.code().size(); i++) {
            var next = method.code().get(i);
            if (next.op() == Op.CALL && next.name().equals("or") && answers.contains(next.arg(0))) {
                // `findByCode(code).or(() -> findByName(name))`: the key of the second may stop the insert.
                return null;
            }
            if (next.op() == Op.CALL && next.name().equals("orElseGet") && answers.contains(next.arg(0))) {
                for (var function : flow.functions().givenTo(method, next)) {
                    var insert = insertIn(function, look.receiverType(), 0);
                    if (insert != null) {
                        return insert;
                    }
                }
            }
            var answer = next.op() == Op.JUMP_IF ? answer(method, next.arg(0), look) : Answer.UNKNOWN;
            if (answer != Answer.UNKNOWN) {
                var ifThere = answer == Answer.IS_THERE ? next.target() : i + 1;
                var ifNone = answer == Answer.IS_THERE ? i + 1 : next.target();
                for (var later = i + 1; later < method.code().size(); later++) {
                    var insert = insertAt(method, method.code().get(later), look.receiverType(), 0);
                    if (insert != null
                            && CodeFlow.leadsTo(method, ifNone, later)
                            && !CodeFlow.leadsTo(method, ifThere, later)) {
                        return insert;
                    }
                }
            }
        }
        return null;
    }

    /// What it means that a condition is true.
    private enum Answer {
        IS_THERE,
        IS_NOT_THERE,
        UNKNOWN;

        private Answer not() {
            return this == UNKNOWN ? UNKNOWN : this == IS_THERE ? IS_NOT_THERE : IS_THERE;
        }
    }

    private Answer answer(Method method, int condition, Instruction look) {
        var origin = flow.onlyOrigin(method, condition);
        if (origin == null) {
            return Answer.UNKNOWN;
        }
        if (origin.op() == Op.UNARY && origin.symbol().equals("!")) {
            return answer(method, origin.arg(0), look).not();
        }
        if (origin.op() == Op.BINARY) {
            var right = constant(method, origin.arg(1));
            return right.isEmpty()
                    ? comparison(
                            method,
                            origin.arg(1),
                            MIRRORED.getOrDefault(origin.symbol(), origin.symbol()),
                            constant(method, origin.arg(0)),
                            look)
                    : comparison(method, origin.arg(0), origin.symbol(), right, look);
        }
        if (!origin.isCall()) {
            return Answer.UNKNOWN;
        }
        if (origin.name().startsWith("exists")) {
            return origin.symbol().equals(look.symbol()) ? Answer.IS_THERE : Answer.UNKNOWN;
        }
        if (origin.args().size() != 1 || !isFound(method, origin.arg(0), look)) {
            return Answer.UNKNOWN;
        }
        return switch (origin.name()) {
            case "isPresent", "nonNull", "isNotEmpty" -> Answer.IS_THERE;
            case "isEmpty", "isNull" -> Answer.IS_NOT_THERE;
            default -> Answer.UNKNOWN;
        };
    }

    /// What `value operator constant` says. `count > 100` is a limit, which no unique key can keep.
    private Answer comparison(Method method, int value, String operator, String constant, Instruction look) {
        if (Set.of("true", "false").contains(constant)) {
            var isSame = operator.equals("==") == constant.equals("true");
            var answer = answer(method, value, look);
            return isSame ? answer : answer.not();
        }
        if (!isFound(method, value, look)) {
            return Answer.UNKNOWN;
        }
        return switch (operator + " " + constant) {
            case "!= null", "!= 0", "> 0", ">= 1" -> Answer.IS_THERE;
            case "== null", "== 0", "<= 0", "< 1" -> Answer.IS_NOT_THERE;
            default -> Answer.UNKNOWN;
        };
    }

    /// The constant in a register, or an empty text.
    private String constant(Method method, int register) {
        var origin = flow.onlyOrigin(method, register);
        return origin != null && origin.op() == Op.CONSTANT ? origin.symbol().replaceFirst("(?<=\\d)[lL]$", "") : "";
    }

    /// Whether this is what the look has found, or the number of it. The variable may get a new object later.
    private boolean isFound(Method method, int register, Instruction look) {
        var origins = flow.functions().origins(method, register).stream()
                .filter(o -> o.op() != Op.NEW)
                .toList();
        return origins.size() == 1 && isFrom(method, origins.get(0), look);
    }

    private boolean isFrom(Method method, Instruction origin, Instruction look) {
        return origin.symbol().equals(look.symbol())
                || (origin.op() == Op.CALL
                        && Set.of("orElse", "size").contains(origin.name())
                        && isFound(method, origin.arg(0), look));
    }

    private @Nullable Insert insertIn(Method method, String repository, int depth) {
        for (var i : method.code()) {
            var insert = insertAt(method, i, repository, depth);
            if (insert != null) {
                return insert;
            }
        }
        return null;
    }

    private @Nullable Insert insertAt(Method method, Instruction call, String repository, int depth) {
        if (call.op() == Op.CALL
                && call.args().size() == 2
                && call.receiverType().equals(repository)
                && SAVE.matcher(call.name()).matches()
                && isNew(method, call.arg(1), repository)) {
            return new Insert(method, call);
        }
        if (depth < MAX_CALLS && call.isCall()) {
            for (var target : flow.program().allTargets(call)) {
                var insert = insertIn(target, repository, depth + 1);
                if (insert != null) {
                    return insert;
                }
            }
        }
        return null;
    }

    /// Whether the object may be a new one, and does not only come from the repository.
    private boolean isNew(Method method, int register, String repository) {
        var origins = flow.functions().origins(method, register);
        return origins.stream().anyMatch(o -> o.op() == Op.NEW)
                || origins.stream()
                        .noneMatch(o -> o.symbol().startsWith("java.util.Optional#")
                                || (o.op() == Op.CALL && o.receiverType().equals(repository)));
    }

    private @Nullable DeclFact entity(Insert insert) {
        var entry = program.declsByKey.get(
                flow.typeOf(insert.method(), insert.call().arg(1)));
        return entry != null && (annotation(entry.decl(), "Entity") != null || isDocument(entry.decl()))
                ? entry.decl()
                : null;
    }

    /// Whether it is kept in MongoDB, where only the annotations of the class or a call make an index.
    private static boolean isDocument(DeclFact entity) {
        return entity.annotations().stream()
                .anyMatch(a -> a.fqName().equals("org.springframework.data.mongodb.core.mapping.Document"));
    }

    private boolean isLocked(Method method, Instruction look) {
        return !flow.locks().heldAt(method, look).isEmpty()
                || flow.components().has(look.symbol(), a -> a.simpleName().equals("Lock"))
                || Stream.concat(
                                Stream.of(method),
                                flow.program().callers(method).stream().map(c -> c.method()))
                        .anyMatch(m -> flow.components()
                                        .has(
                                                m.key(),
                                                a -> a.settings().toString().contains("SERIALIZABLE"))
                                || m.code().stream()
                                        .anyMatch(i -> i.isCall()
                                                && i.name()
                                                        .toLowerCase(Locale.ROOT)
                                                        .contains("lock")));
    }

    /// The columns that a name like `existsByUserIdAndName` asks for, or null if they are not known or it is no
    /// question
    /// for equal values.
    private @Nullable Set<String> columns(DeclFact entity, String condition) {
        var result = new TreeSet<String>();
        for (var part : condition.replaceFirst("OrderBy.*", "").split("And(?=[A-Z])", -1)) {
            var property = HINT.matcher(part).replaceFirst("");
            // `findFirstByOrderByName` asks for no value at all.
            var column = property.isEmpty() ? null : column(entity, property);
            if (column == null) {
                return null;
            }
            result.add(column);
        }
        return result;
    }

    private @Nullable String column(DeclFact entity, String property) {
        var name = property.substring(0, 1).toLowerCase(Locale.ROOT) + property.substring(1);
        var field = program.declsByKey.get(entity.key() + "#" + name);
        if (field != null) {
            return annotation(field.decl(), "Id") != null ? null : columnOf(field.decl());
        }
        var relation = name.endsWith("Id")
                ? program.declsByKey.get(entity.key() + "#" + name.substring(0, name.length() - 2))
                : null;
        return relation == null ? null : name(relation.decl(), "JoinColumn", snake(name));
    }

    private static String columnOf(DeclFact field) {
        return isRelation(field)
                ? name(field, "JoinColumn", snake(field.name()) + "_id")
                : name(field, "Column", snake(field.name()));
    }

    private static boolean isRelation(DeclFact field) {
        return annotation(field, "ManyToOne") != null || annotation(field, "OneToOne") != null;
    }

    private static String table(DeclFact entity) {
        return name(entity, "Table", snake(entity.name()));
    }

    /// The `name` in the annotation, or the default.
    private static String name(DeclFact declaration, String annotation, String otherwise) {
        var found = annotation(declaration, annotation);
        var names = found == null ? List.<String>of() : found.attrStrings().getOrDefault("name", List.of());
        return (names.isEmpty() ? otherwise : names.get(0))
                .replaceAll("[\"`]", "")
                .toLowerCase(Locale.ROOT);
    }

    private static @Nullable AnnotationFact annotation(DeclFact declaration, String name) {
        return declaration.annotations().stream()
                .filter(a -> a.simpleName().equals(name) && a.fqName().contains(".persistence."))
                .findFirst()
                .orElse(null);
    }

    private static String snake(String name) {
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    /// Whether the schema is known and lets two rows have the same values in these columns.
    private boolean isWithoutKey(DeclFact entity, String table, Set<String> columns) {
        if (isDocument(entity)) {
            return !hasIndex(entity);
        }
        var resources = program.facts.resources();
        var isKnown = resources.tables().isEmpty()
                ? program.facts.config().stream()
                        .anyMatch(e -> (e.key().endsWith("ddl-auto") || e.key().endsWith("hbm2ddl.auto"))
                                && MADE_BY_HIBERNATE.matcher(e.value().strip()).matches())
                : resources.tables().contains(table);
        return isKnown
                && resources.uniqueKeys().stream()
                        .filter(k -> k.table().equals(table))
                        // A key with more columns may stop the second row as well, if both have the same values.
                        .noneMatch(k ->
                                columns.containsAll(k.columns()) || k.columns().containsAll(columns))
                && !hasKeyInCode(entity, columns);
    }

    /// Whether anything makes a unique index of MongoDB, for this or for any collection.
    private boolean hasIndex(DeclFact entity) {
        return Stream.concat(Stream.of(entity), fields(entity))
                        .flatMap(d -> d.annotations().stream())
                        .anyMatch(a -> a.settings().toString().contains("unique"))
                || flow.program().methods().stream()
                        .flatMap(m -> m.code().stream())
                        .anyMatch(i -> i.isCall()
                                && Set.of("ensureIndex", "createIndex").contains(i.name()));
    }

    private Stream<DeclFact> fields(DeclFact entity) {
        return program.declsByOwner.getOrDefault(entity.key(), List.of()).stream()
                .map(e -> e.decl())
                .filter(DeclFact::isInstanceField);
    }

    /// Whether the annotations of the entity name a key. Those of the class are taken for one that fits.
    private boolean hasKeyInCode(DeclFact entity, Set<String> columns) {
        var table = annotation(entity, "Table");
        return (table != null && table.settings().stream().anyMatch(s -> s.contains("unique")))
                || entity.annotations().stream().anyMatch(a -> a.simpleName().equals("NaturalId"))
                || fields(entity)
                        .filter(d -> d.annotations().stream()
                                .anyMatch(a -> a.simpleName().equals("NaturalId")
                                        || a.settings().stream()
                                                .anyMatch(
                                                        s -> s.replace(" ", "").equals("unique=true"))))
                        .anyMatch(d -> columns.contains(columnOf(d)));
    }

    private Finding.Item finding(Method method, Instruction look, Insert insert, String table, Set<String> columns) {
        var names = String.join(", ", columns);
        var evidence = new ArrayList<>(List.of(
                "two requests at the same time both hear that there is none, and " + flow.callName(insert.call())
                        + " runs in each of them" + flow.at(insert.method(), insert.call()),
                "the table `" + table + "` has no unique key for `" + names + "`"));
        if (look.name().startsWith("find") && !look.name().contains("First")) {
            evidence.add("with two rows, each later " + flow.callName(look) + " fails, if it expects one result");
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + look.symbol())
                .message("two requests at once can insert the same `" + names + "` twice into `" + table + "`")
                .pos(flow.posOf(method, look))
                .evidence(evidence)
                .fix("add a unique key for `" + names + "` to the table, and handle `DataIntegrityViolationException`")
                .legitIf("rows that are there twice do no harm — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

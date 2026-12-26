package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports queries of repositories that change data and fail whenever they run.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UpdateQueryRule {
    private static final String PACKAGE = "org.springframework.data.jpa.repository.";
    static final String QUERY = PACKAGE + "Query";
    private static final Pattern CHANGE =
            Pattern.compile("\\s*(?:update|delete|insert)\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern RETURNING =
            Pattern.compile(".*\\breturning\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern DERIVED_DELETE = Pattern.compile("(?:delete|remove)\\w*By[A-Z]\\w*");

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;

    /// Queries that Spring Data runs as a `select`, since nothing says that they change something.
    public static List<Finding.Item> missingModifying(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            var method = entry.decl();
            if (method.kind() == DeclKind.METHOD
                    && method.annotations().stream().anyMatch(UpdateQueryRule::isChange)
                    && method.annotations().stream()
                            .noneMatch(a -> a.simpleName().equals("Modifying"))) {
                findings.add(unmarked(rule, method));
            }
        }
        return findings;
    }

    private static boolean isChange(AnnotationFact annotation) {
        // One that returns rows runs like a `select`.
        return changes(annotation)
                && textOf(annotation).stream()
                        .noneMatch(q -> RETURNING.matcher(q).matches());
    }

    static boolean changes(AnnotationFact annotation) {
        return textOf(annotation).stream().anyMatch(q -> CHANGE.matcher(q).matches());
    }

    private static List<String> textOf(AnnotationFact annotation) {
        return annotation.fqName().equals(QUERY)
                ? annotation.attrStrings().getOrDefault("value", List.of())
                : List.of();
    }

    private static Finding.Item unmarked(Rules.Rule rule, DeclFact method) {
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("`" + method.name() + "` changes data without `@Modifying`, so each call throws an exception")
                .pos(method.pos())
                .evidence(List.of(
                        "Spring Data runs a `@Query` as a `select` unless `@Modifying` says otherwise",
                        "nothing checks that before the first call"))
                .fix("put `@Modifying` on the method, and call it in a transaction")
                .autofix(Finding.Rewrite.annotate(method.declPos(), "@Modifying", PACKAGE + "Modifying"))
                .legitIf("nothing calls the method — suppress with `" + rule.suppression() + "`")
                .build();
    }

    /// Changes that JPA refuses, since there is no transaction.
    public static List<Finding.Item> withoutTransaction(Program program, Rules.Rule rule) {
        var check = new UpdateQueryRule(program, program.flow(), rule);
        Map<String, Finding.Item> byCall = new TreeMap<>();
        for (var method : check.flow.reportableMethods()) {
            if (Transactions.isBackground(check.flow, method) || Transactions.isHandler(check.flow, method)) {
                Transactions.visitWithout(check.flow, method, visit -> {
                    for (var i : visit.method().code()) {
                        if (check.needsTransaction(i)) {
                            byCall.putIfAbsent(visit.method().key() + "#" + i.symbol(), check.finding(visit, i));
                        }
                    }
                });
            }
        }
        return List.copyOf(byCall.values());
    }

    private boolean needsTransaction(Instruction call) {
        if (call.op() != Op.CALL || !Transactions.isJpa(program, flow, call.receiverType())) {
            return false;
        }
        var declared = flow.components().declaration(call.symbol());
        if (declared == null) {
            return false;
        }
        var isQuery = declared.annotations().stream().anyMatch(a -> a.fqName().equals(QUERY));
        var isUpdate = declared.annotations().stream().anyMatch(a -> a.fqName().equals(PACKAGE + "Modifying"));
        var isDelete = !isQuery && DERIVED_DELETE.matcher(call.name()).matches();
        return (isUpdate || isDelete)
                && !hasTransaction(call.symbol())
                && flow.program().supertypes(call.receiverType()).stream().noneMatch(this::hasTransaction);
    }

    private boolean hasTransaction(String declaration) {
        return flow.components()
                .has(
                        declaration,
                        a -> CallInTransactionRule.TRANSACTIONAL.contains(a.fqName())
                                || a.metaAnnotationFqNames().stream()
                                        .anyMatch(CallInTransactionRule.TRANSACTIONAL::contains));
    }

    private Finding.Item finding(Transactions.Visit visit, Instruction call) {
        var method = visit.method();
        var start = visit.way().isEmpty() ? method : visit.way().get(0).method();
        var evidence = new ArrayList<>(flow.describeCalls(visit.way()));
        evidence.add("nothing between `" + flow.nameOf(start) + "`" + flow.at(start)
                + " and this call has `@Transactional`");
        evidence.add("Spring Data only gives `save` and the other methods of its own a transaction");
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + call.symbol())
                .message(flow.callName(call)
                        + " needs a transaction, and there is none, so this throws `TransactionRequiredException`")
                .pos(flow.posOf(method, call))
                .evidence(evidence)
                .fix("put `@Transactional` on `" + flow.nameOf(method) + "` or on the method of `"
                        + Program.simpleName(Keys.owner(call.symbol())) + "`")
                .legitIf("a caller opens a transaction in another way — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports methods that delete the old rows and then insert the new ones without a transaction around both.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReplaceWithoutTransactionRule {
    /// Tables that the program can fill again by itself.
    private static final Pattern DERIVED =
            Pattern.compile("(?i).*(?:cache|captcha|embedding|index|session|temp|tmp|token).*");
    private static final Pattern STATEMENT = Pattern.compile(
            "\\s*(delete\\s+from|insert\\s+(?:ignore\\s+)?into)\\s+([\\w.\"`]+).*",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final CodeFlow flow;
    private final Rules.Rule rule;

    /// A change of one table.
    ///
    /// @param at the number of the instruction
    private record Change(boolean isDelete, String table, int at) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new ReplaceWithoutTransactionRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var changes = check.changes(method);
            for (var delete : changes) {
                var insert = !delete.isDelete()
                        ? null
                        : changes.stream()
                                .filter(c -> !c.isDelete()
                                        && c.table().equals(delete.table())
                                        && c.at() > delete.at()
                                        && CodeFlow.leadsToInSameRound(method, delete.at(), c.at()))
                                .findFirst()
                                .orElse(null);
                if (insert != null && !DERIVED.matcher(delete.table()).matches() && !check.isInTransaction(method)) {
                    findings.add(check.finding(method, delete, insert));
                    break;
                }
            }
        }
        return findings;
    }

    private List<Change> changes(Method method) {
        var result = new ArrayList<Change>();
        for (var at = 0; at < method.code().size(); at++) {
            var change = change(method, method.code().get(at), at);
            if (change != null) {
                result.add(change);
            }
        }
        return result;
    }

    private @Nullable Change change(Method method, Instruction call, int at) {
        if (call.op() != Op.CALL || flow.remote().kindOf(call) != Kind.DATABASE) {
            return null;
        }
        if (call.symbol().startsWith("org.springframework.jdbc.")) {
            var texts = call.args().size() < 2 ? null : flow.strings(method, call.arg(1));
            var statement = STATEMENT.matcher(texts == null || texts.isEmpty() ? "" : texts.get(0));
            return statement.matches()
                    ? new Change(
                            statement.group(1).toLowerCase(Locale.ROOT).startsWith("delete"),
                            statement.group(2).toLowerCase(Locale.ROOT),
                            at)
                    : null;
        }
        var name = call.name();
        var isDelete = name.startsWith("delete") || name.startsWith("remove");
        var isInsert = name.startsWith("save") || name.startsWith("insert") || name.startsWith("batchInsert");
        var type = flow.program().type(call.receiverType());
        return (isDelete || isInsert) && type != null && type.isInProgram() && !isMongo(call, method)
                ? new Change(isDelete, call.receiverType(), at)
                : null;
    }

    /// MongoDB has no transactions unless the program sets them up.
    private boolean isMongo(Instruction call, Method method) {
        return flow.program().supertypes(call.receiverType()).stream().anyMatch(t -> t.contains(".mongodb."))
                || call.args().stream()
                        .skip(1)
                        .anyMatch(a -> flow.components()
                                .has(flow.typeOf(method, a), d -> d.fqName().contains(".mongodb.")));
    }

    /// Whether the method, or one that leads to it, opens a transaction with an annotation or by hand.
    private boolean isInTransaction(Method method) {
        return flow.withCallers(method, 3).stream()
                .anyMatch(m -> Transactions.around(flow, m) != null
                        || m.code().stream()
                                .anyMatch(i -> i.symbol().contains(".transaction.")
                                        || i.name().equals("setAutoCommit")));
    }

    /// Whether Spring gets to open a transaction, and nothing but the database would have to wait in it.
    private boolean canBeTransactional(Method method, DeclFact declaration) {
        var callers = flow.program().callers(method);
        return declaration.visibility() == Visibility.PUBLIC
                && !declaration.isFinal()
                && !declaration.isStatic()
                // Spring puts a subclass in front of the class.
                && !flow.components().isFinal(method.owner())
                // Who catches an error keeps the rest today, and would lose all of it.
                && method.regions().isEmpty()
                && flow.components().isSingleton(method.owner())
                && !callers.isEmpty()
                && callers.stream().noneMatch(c -> c.method().owner().equals(method.owner()))
                && flow.remote().way(method, Kind.SERVER).isEmpty();
    }

    /// The method itself, or the nearest one that Spring can put a transaction around if this one is private.
    private Method openMethod(Method method) {
        var seen = new TreeSet<String>();
        for (var at = method; seen.add(at.key()); ) {
            var declaration = flow.components().declaration(at.key());
            var callers = flow.program().callers(at);
            if (declaration == null || declaration.visibility() != Visibility.PRIVATE || callers.isEmpty()) {
                return at;
            }
            at = callers.get(0).method();
        }
        return method;
    }

    private Finding.Item finding(Method method, Change delete, Change insert) {
        var first = method.code().get(delete.at());
        var second = method.code().get(insert.at());
        var table = Program.simpleName(delete.table().replaceAll("[\"`]", ""));
        var declaration = flow.components().declaration(method.key());
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key() + "#" + table)
                .message("if the insert fails, the old rows of `" + table + "` are gone and there are no new ones")
                .pos(flow.posOf(method, first))
                .evidence(List.of(
                        flow.callName(first) + " deletes them and commits right away",
                        flow.callName(second) + " inserts the new ones after that" + flow.at(method, second),
                        "neither `" + flow.nameOf(method) + "` nor what calls it opens a transaction"))
                .fix("put `@Transactional` on `" + flow.nameOf(openMethod(method)) + "`")
                .autofix(
                        declaration != null && canBeTransactional(method, declaration)
                                ? Finding.Rewrite.annotate(
                                        declaration.declPos(),
                                        "@Transactional",
                                        "org.springframework.transaction.annotation.Transactional")
                                : null)
                .legitIf("the rows can be made again at any time — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

package io.pfaulabs.jakiri.rules.bugs.data;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Remote.Kind;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports requests that load a whole table to pick a few rows from it, or to count them.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LoadAllRule {
    private static final Set<String> EVERYTHING = Set.of("findAll", "getAll", "listAll", "selectAll");

    /// Steps of a stream that leave most rows out.
    private static final Set<String> PICKS = Set.of("anyMatch", "count", "filter", "noneMatch");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new LoadAllRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            if (check.flow.components().runsPerRequest(method)) {
                var occurrences = new OccurrenceCounter();
                for (var i : method.code()) {
                    if (check.loadsEverything(method, i)) {
                        method.code().stream()
                                .filter(use -> check.isPick(method, use, i))
                                .findFirst()
                                .ifPresent(use -> findings.add(check.finding(method, i, use, occurrences)));
                    }
                }
            }
        }
        return findings;
    }

    private boolean loadsEverything(Method method, Instruction call) {
        if (call.op() != Op.CALL || call.args().size() != 1 || call.to() == Instruction.NONE) {
            return false;
        }
        var way = flow.remote().way(method, Kind.DATABASE, call);
        return !way.isEmpty()
                && EVERYTHING.contains(way.get(way.size() - 1).call().name());
    }

    /// Whether the call throws away most of the rows: a filter right behind the query, or `size()` of all of them.
    private boolean isPick(Method method, Instruction use, Instruction query) {
        if (use.op() != Op.CALL || use.args().isEmpty()) {
            return false;
        }
        var source = flow.onlyOrigin(method, use.arg(0));
        if (source == null) {
            return false;
        }
        if (use.symbol().startsWith("java.util.stream.") && PICKS.contains(use.name())) {
            return source.name().equals("stream")
                    && (use.name().equals("count") || dependsOnRequest(method, use))
                    && query.equals(flow.onlyOrigin(method, source.arg(0)));
        }
        // A list in a variable is there for more than its size.
        return use.name().equals("size") && use.arg(0) == query.to();
    }

    /// Whether the condition compares the rows with a value from around it, so that it keeps few of them.
    private boolean dependsOnRequest(Method method, Instruction pick) {
        return flow.functions().origins(method, pick.arg(1)).stream()
                .anyMatch(o -> o.op() == Op.LAMBDA && !o.args().isEmpty());
    }

    private Finding.Item finding(Method method, Instruction query, Instruction use, OccurrenceCounter occurrences) {
        var isCount = use.name().equals("size") || use.name().equals("count");
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + query.symbol()))
                .message("each request loads the whole table to "
                        + (isCount ? "count its rows" : "keep some of its rows"))
                .pos(flow.posOf(method, query))
                .evidence(List.of(
                        flow.callName(query) + " returns every row" + flow.at(method, query),
                        "`" + use.name() + "` throws them away again" + flow.at(method, use)))
                .fix(isCount ? "let the database count" : "put the condition into the query")
                .autofix(
                        use.name().equals("size") && query.symbol().startsWith("org.springframework.data.repository.")
                                ? Finding.Rewrite.of(
                                        flow.posOf(method, use),
                                        "\\A(.+)\\.\\s*findAll\\s*\\(\\s*\\)\\s*\\.\\s*size\\s*\\(\\s*\\)\\z",
                                        "(int) $1.count()")
                                : null)
                .legitIf("the table always stays small — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

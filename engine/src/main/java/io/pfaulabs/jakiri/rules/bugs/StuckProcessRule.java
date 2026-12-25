package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Loop;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports external programs that are waited for in an order in which they can hang forever.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class StuckProcessRule {
    private static final Set<String> STARTS = Set.of(
            "java.lang.ProcessBuilder#start()",
            "java.lang.Runtime#exec(java.lang.String)",
            "java.lang.Runtime#exec(java.lang.String[])");
    private static final Set<String> OUTPUTS = Set.of("getInputStream", "inputReader");
    private static final Set<String> READS = Set.of("collect", "lines", "readAllBytes", "readLine", "transferTo");
    /// Programs that say so little that it fits into the buffer.
    private static final Pattern BRIEF = Pattern.compile("--?version|-V|which|where|command -v.*");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new StuckProcessRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            for (var i : method.code()) {
                var finding = i.isCall() && STARTS.contains(i.symbol()) ? check.check(method, i) : null;
                if (finding != null) {
                    findings.add(finding);
                }
            }
        }
        return findings;
    }

    private Finding.@Nullable Item check(Method method, Instruction start) {
        var code = method.code();
        var process = CodeFlow.copiesOf(method, start.to());
        var waits = first(
                method, at -> isOn(code.get(at), process) && code.get(at).name().equals("waitFor"));
        var output = first(
                method,
                at -> isOn(code.get(at), process)
                        && OUTPUTS.contains(code.get(at).name()));
        var isElsewhere = code.stream()
                .anyMatch(i -> (i.isCall()
                                && (i.name().startsWith("redirectOutput")
                                        || i.name().equals("inheritIO")))
                        || (i.op() == Op.LAMBDA && i.args().stream().anyMatch(process::contains)));
        if (waits < 0 || output < 0 || isElsewhere) {
            return null;
        }
        var hasTimeout = code.get(waits).args().size() > 1;
        if (waits < output) {
            // A loop may wait for a moment and read in turns, unless each round starts a program of its own.
            var started = code.indexOf(start);
            if (code.stream().skip(waits).anyMatch(i -> i.target() > started && i.target() <= waits)) {
                return null;
            }
            var isBrief = code.stream()
                    .anyMatch(i ->
                            i.op() == Op.CONSTANT && BRIEF.matcher(i.symbol()).matches());
            return isBrief ? null : waitsFirst(method, waits, output, hasTimeout);
        }
        var text = Loop.dependents(method, code.get(output).to(), output, waits);
        var read = first(
                method,
                at -> at > output
                        && at < waits
                        && isOn(code.get(at), text)
                        && READS.contains(code.get(at).name())
                        // A single line is there long before the end.
                        && (!code.get(at).name().equals("readLine") || CodeFlow.leadsTo(method, at + 1, at)));
        // `while (reader.ready())` never waits for more.
        var isPolled = code.stream()
                .anyMatch(i -> i.op() == Op.CALL && Set.of("available", "ready").contains(i.name()));
        return hasTimeout && read >= 0 && !isPolled ? readsFirst(method, waits, read) : null;
    }

    private static int first(Method method, IntPredicate wanted) {
        return IntStream.range(0, method.code().size())
                .filter(wanted)
                .findFirst()
                .orElse(-1);
    }

    private static boolean isOn(Instruction call, Set<Integer> objects) {
        return call.op() == Op.CALL && objects.contains(call.arg(0));
    }

    private Finding.Item waitsFirst(Method method, int waits, int output, boolean hasTimeout) {
        return finding(method, waits)
                .message("the program stops for good once its output fills the buffer, since nobody reads it yet")
                .evidence(List.of(
                        "`waitFor` waits until the program ends, and the program waits until somebody reads its output",
                        "the output is read only after that"
                                + flow.at(method, method.code().get(output)),
                        hasTimeout
                                ? "so a long output looks like a timeout, and gets lost"
                                : "there is no timeout, so the thread waits forever"))
                .fix("read the output first, or send it to a file with `redirectOutput`")
                .legitIf("the output always stays under a few kilobytes — suppress with `" + rule.suppression() + "`")
                .build();
    }

    private Finding.Item readsFirst(Method method, int waits, int read) {
        return finding(method, waits)
                .message("this timeout never fires, since the output is read to its end before it starts")
                .evidence(List.of(
                        flow.callName(method.code().get(read)) + " returns only when the program ends"
                                + flow.at(method, method.code().get(read)),
                        "a program that hangs keeps the thread in there, and `waitFor` is never reached"))
                .fix("read the output in another thread, or send it to a file with `redirectOutput`, and wait here")
                .legitIf("the program always ends by itself — suppress with `" + rule.suppression() + "`")
                .build();
    }

    private Finding.Item.ItemBuilder finding(Method method, int at) {
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .pos(flow.posOf(method, method.code().get(at)));
    }
}

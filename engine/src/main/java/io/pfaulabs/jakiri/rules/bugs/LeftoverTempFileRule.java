package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports temporary files that nothing deletes, so that the disk fills up.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LeftoverTempFileRule {
    private static final List<String> MAKES = List.of(
            "java.nio.file.Files#createTempFile(",
            "java.nio.file.Files#createTempDirectory(",
            "java.io.File#createTempFile(");
    private static final Pattern DELETES = Pattern.compile("(?i).*(?:delete|clean|remove|move|renameTo).*");
    /// Calls that return the same file in another form.
    private static final Set<String> SAME = Set.of(
            "getAbsoluteFile",
            "getAbsolutePath",
            "getCanonicalFile",
            "getCanonicalPath",
            "getPath",
            "normalize",
            "toAbsolutePath",
            "toFile",
            "toPath",
            "toRealPath",
            "toString");

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new LeftoverTempFileRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            for (var i : method.code()) {
                if (i.op() == Op.CALL_STATIC
                        && MAKES.stream().anyMatch(i.symbol()::startsWith)
                        && check.isLeft(method, i)) {
                    findings.add(check.finding(method, i, occurrences));
                }
            }
        }
        return findings;
    }

    /// Whether the file neither leaves the method nor gets deleted in it.
    private boolean isLeft(Method method, Instruction made) {
        var names = names(method, made.to());
        for (var i : method.code()) {
            if (i.args().stream().noneMatch(names::contains)) {
                continue;
            }
            var leaves = switch (i.op()) {
                case RETURN, SET_FIELD, SET_ELEMENT, LAMBDA, METHOD_REFERENCE, THROW -> true;
                case NEW ->
                    !i.symbol().startsWith("java.io.")
                            || !flow.program().allTargets(i).isEmpty();
                case CALL, CALL_EXACT, CALL_STATIC -> DELETES.matcher(i.name()).matches() || isHandedOver(i, names);
                default -> false;
            };
            if (leaves) {
                return false;
            }
        }
        return true;
    }

    /// Whether the call gives the file to code that may keep or delete it, rather than only read or write it.
    private static boolean isHandedOver(Instruction call, Set<Integer> names) {
        var isIo = call.symbol().startsWith("java.nio.file.") || call.symbol().startsWith("java.io.");
        return !isIo && call.args().stream().skip(call.op() == Op.CALL ? 1 : 0).anyMatch(names::contains);
    }

    /// The registers that hold the file.
    private static Set<Integer> names(Method method, int file) {
        var names = new TreeSet<Integer>(Set.of(file));
        for (var isChanged = true; isChanged; ) {
            isChanged = false;
            for (var i : method.code()) {
                var isSame = i.op() == Op.MOVE
                        || i.op() == Op.CAST
                        || (i.op() == Op.CALL
                                && SAME.contains(i.name())
                                && i.args().size() == 1);
                if (isSame && i.to() != Instruction.NONE && names.contains(i.arg(0))) {
                    isChanged |= names.add(i.to());
                }
            }
        }
        return names;
    }

    private Finding.Item finding(Method method, Instruction made, OccurrenceCounter occurrences) {
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key()))
                .message("nothing deletes this temporary file, so each call leaves one more on the disk")
                .pos(flow.posOf(method, made))
                .evidence(List.of(
                        "`" + flow.nameOf(method) + "` neither deletes the file nor hands it to anyone who could",
                        "Java does not delete temporary files by itself, and a container has no job that does"))
                .fix("delete it in a `finally` with `Files.deleteIfExists`")
                .legitIf("the file has to stay for somebody to look at — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

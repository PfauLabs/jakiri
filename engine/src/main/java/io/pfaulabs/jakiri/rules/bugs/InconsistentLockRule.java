package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Locks.Access;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Reports fields that most of the code guards with a lock and some of it does not. */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class InconsistentLockRule {
    private static final int MIN_GUARDED = 3;
    private static final int MAX_CALLERS = 3;

    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new InconsistentLockRule(program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var entry : check.flow.locks().accesses().entrySet()) {
            var finding = check.check(entry.getKey(), entry.getValue());
            if (finding != null) {
                findings.add(finding);
            }
        }
        return findings;
    }

    private Finding.@Nullable Item check(String field, List<Access> all) {
        var info = flow.program().field(field);
        if (info == null || info.isFinal() || info.isVolatile()) {
            return null;
        }
        var owner = field.substring(0, field.indexOf('#'));
        // Nobody else has the object yet while its constructor runs.
        var shared = all.stream()
                .filter(a -> !flow.locks().isConstruction(a.method())
                        && a.method().owner().equals(owner))
                .toList();
        Map<String, Integer> guards = new TreeMap<>();
        shared.forEach(a -> a.held().forEach(lock -> guards.merge(lock, 1, Integer::sum)));
        var lock = guards.entrySet().stream()
                .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .orElse(null);
        if (lock == null || lock.getValue() < MIN_GUARDED) {
            return null;
        }
        var guarded =
                shared.stream().filter(a -> a.held().contains(lock.getKey())).toList();
        var bare = shared.stream()
                .filter(a -> !a.held().contains(lock.getKey()) && flow.isReportable(a.method()))
                .toList();
        // Code that one method runs under a lock taken for another reason says little about the field.
        var takers = guarded.stream()
                .map(Access::method)
                .distinct()
                .filter(m -> flow.locks().takes(m, lock.getKey()))
                .count();
        var isAlsoLocked = bare.stream().anyMatch(a -> flow.locks().isCalledWith(a.method(), lock.getKey()));
        if (takers + (isAlsoLocked ? 1 : 0) < 2) {
            return null;
        }
        // An unguarded read may see an old value, which is often fine. An unguarded write loses the other one.
        var writes = bare.stream().filter(Access::isWrite).findFirst().orElse(null);
        return writes == null || guarded.size() < bare.size() * 2
                ? null
                : finding(field, lock.getKey(), guarded, writes);
    }

    private Finding.Item finding(String field, String lock, List<Access> guarded, Access bare) {
        var name = "`" + field.substring(field.indexOf('#') + 1) + "`";
        var lockName =
                "`" + (lock.contains("#") ? lock.substring(lock.indexOf('#') + 1) : Program.simpleName(lock)) + "`";
        var write = guarded.stream().filter(Access::isWrite).findFirst().orElse(guarded.get(0));
        var evidence = new ArrayList<String>();
        evidence.add(guarded.size() + " other reads and writes hold " + lockName + ", such as in `"
                + flow.nameOf(write.method()) + "` ("
                + flow.posOf(write.method(), write.instruction()).location() + ")");
        // A private method depends on who calls it, and that may be far away.
        var way = bare.method();
        for (var steps = 0; steps < MAX_CALLERS; steps++) {
            var caller = flow.locks().callerWithout(way, lock);
            if (caller == null) {
                break;
            }
            evidence.add("`" + flow.nameOf(caller.method()) + "` calls `" + flow.nameOf(way) + "` without it ("
                    + flow.posOf(caller.method(), caller.call()).location() + ")");
            way = caller.method();
        }
        return Finding.Item.builder()
                .rule(rule)
                .key(field)
                .message(name + " is changed here without the lock that the other code holds for it")
                .pos(flow.posOf(bare.method(), bare.instruction()))
                .evidence(evidence)
                .fix("take " + lockName + " here as well, or make the field `volatile` if each access stands alone")
                .legitIf("only one thread can get here — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

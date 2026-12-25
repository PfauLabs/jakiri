package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports lookups with a new object of a class without `equals`, which never find anything.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class IdentityLookupRule {
    private static final Set<String> LOOKUPS = Set.of(
            "contains", "containsKey", "containsValue", "get", "getOrDefault", "indexOf", "lastIndexOf", "remove");

    private static final Set<String> WRITES_EQUALS = Set.of("Data", "EqualsAndHashCode", "Value");

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new IdentityLookupRule(program, program.flow(), rule);
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            for (var i : method.code()) {
                if (i.op() != Op.CALL
                        || i.args().size() < 2
                        || !i.symbol().startsWith("java.util.")
                        || !LOOKUPS.contains(i.name())) {
                    continue;
                }
                var origin = check.flow.onlyOrigin(method, i.arg(1));
                if (origin != null && origin.op() == Op.NEW && check.hasNoEquals(origin.type())) {
                    findings.add(check.finding(method, i, origin, occurrences));
                }
            }
        }
        return findings;
    }

    private boolean hasNoEquals(String type) {
        for (var name : flow.program().supertypes(type)) {
            var declaration = program.declsByKey.get(name);
            if (declaration == null) {
                var info = flow.program().type(name);
                if (!name.equals("java.lang.Object") && (info == null || !info.isInterface())) {
                    return false;
                }
                continue;
            }
            var decl = declaration.decl();
            if (decl.kind() == DeclKind.RECORD
                    || decl.kind() == DeclKind.ENUM
                    || flow.program().method(name + "#equals(java.lang.Object)") != null
                    || decl.annotations().stream().anyMatch(a -> WRITES_EQUALS.contains(a.simpleName()))) {
                return false;
            }
        }
        return program.declsByKey.containsKey(type);
    }

    private Finding.Item finding(Method method, Instruction call, Instruction made, OccurrenceCounter occurrences) {
        var type = "`" + Program.simpleName(made.type()) + "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + call.symbol()))
                .message("`" + call.name() + "` never finds this new " + type + ", since the class has no `equals`")
                .pos(flow.posOf(method, call))
                .evidence(List.of(
                        "the object is made right here" + flow.at(method, made),
                        "without `equals`, an object only equals itself"))
                .fix("write `equals` and `hashCode`, or make " + type + " a record")
                .legitIf("the lookup is meant to find nothing — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

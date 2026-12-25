package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports objects made with `new` whose fields only the framework would fill.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UninjectedInstanceRule {
    private static final Set<String> INJECTED = Set.of(
            "org.springframework.beans.factory.annotation.Autowired",
            "org.springframework.beans.factory.annotation.Value",
            "jakarta.annotation.Resource",
            "javax.annotation.Resource",
            "jakarta.inject.Inject",
            "javax.inject.Inject");

    /// Calls that hand an object to the framework after all.
    private static final Set<String> HANDED_OVER =
            Set.of("autowireBean", "initializeBean", "injectMembers", "registerSingleton", "registerBean");

    private final CodeFlow flow;
    private final Rules.Rule rule;
    /// The fields that only the framework fills, by the class.
    private final Map<String, List<DeclFact>> injected = new TreeMap<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new UninjectedInstanceRule(program.flow(), rule);
        for (var entry : program.prodDecls) {
            var field = entry.decl();
            if (field.kind() == DeclKind.FIELD
                    && !field.isStatic()
                    && field.ownerKey() != null
                    && field.annotations().stream().anyMatch(a -> INJECTED.contains(a.fqName()))
                    && check.flow.functions().writtenTo(field.key()).isEmpty()) {
                check.injected
                        .computeIfAbsent(field.ownerKey(), k -> new ArrayList<>())
                        .add(field);
            }
        }
        var findings = new ArrayList<Finding.Item>();
        for (var method : check.flow.reportableMethods()) {
            var occurrences = new OccurrenceCounter();
            for (var i : method.code()) {
                if (i.op() == Op.NEW && check.injected.containsKey(i.type()) && !check.isHandedOver(method, i)) {
                    findings.add(check.finding(method, i, occurrences));
                }
            }
        }
        return findings;
    }

    /// Whether the framework gets the object and fills its fields then.
    private boolean isHandedOver(Method method, Instruction made) {
        var declaration = flow.components().declaration(method.key());
        var isBean = declaration != null
                && declaration.annotations().stream()
                        .anyMatch(a ->
                                a.simpleName().equals("Bean") || a.simpleName().equals("Produces"));
        return isBean
                || method.code().stream()
                        .anyMatch(i -> HANDED_OVER.contains(i.name())
                                || (i.op() == Op.RETURN
                                        && !i.args().isEmpty()
                                        && made.equals(flow.onlyOrigin(method, i.arg(0)))
                                        && isBeanMethodCalling(method)));
    }

    /// A method that only bean methods call, such as a helper of a configuration.
    private boolean isBeanMethodCalling(Method method) {
        var callers = flow.program().callers(method);
        return !callers.isEmpty()
                && callers.stream().allMatch(c -> {
                    var declaration = flow.components().declaration(c.method().key());
                    return declaration != null
                            && declaration.annotations().stream()
                                    .anyMatch(a -> a.simpleName().equals("Bean"));
                });
    }

    private Finding.Item finding(Method method, Instruction made, OccurrenceCounter occurrences) {
        var type = "`" + Program.simpleName(made.type()) + "`";
        var field = injected.getOrDefault(made.type(), List.of()).get(0);
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(method.key() + "#" + made.type()))
                .message("this " + type + " has no `" + field.name()
                        + "`, since the framework only fills the objects that it makes")
                .pos(flow.posOf(method, made))
                .evidence(List.of("nothing but the framework sets `" + field.name() + "` ("
                        + field.pos().location() + ")"))
                .fix("take the object from the framework: inject it, or pass what it needs to its constructor")
                .legitIf("the object is only used for methods that need no other bean — suppress with `"
                        + rule.suppression() + "`")
                .build();
    }
}

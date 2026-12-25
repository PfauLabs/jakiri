package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.core.TypeNames;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/// Reports events of Spring that the program publishes and nothing listens to.
@UtilityClass
public final class UnheardEventRule {
    private static final Set<String> LISTENS = Set.of(
            "org.springframework.context.event.EventListener",
            "org.springframework.transaction.event.TransactionalEventListener");

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var flow = program.flow();
        var heard = heard(program);
        Map<String, Finding.Item> byEvent = new TreeMap<>();
        for (var method : flow.reportableMethods()) {
            for (var i : method.code()) {
                if (i.op() != Op.CALL
                        || !i.name().equals("publishEvent")
                        || !i.symbol().startsWith("org.springframework.context.")) {
                    continue;
                }
                for (var origin : flow.functions().origins(method, i.arg(1))) {
                    var type = flow.program().type(origin.type());
                    var entry = program.declsByKey.get(origin.type());
                    if (origin.op() == Op.NEW
                            && type != null
                            && type.isInProgram()
                            && entry != null
                            && entry.decl().annotations().stream()
                                    .noneMatch(a -> a.simpleName().equals("Externalized"))
                            && !program.isExternalApi(entry)
                            && flow.program().supertypes(origin.type()).stream().noneMatch(heard::contains)) {
                        byEvent.putIfAbsent(
                                origin.type(), finding(program, rule, method, origin.type(), flow.posOf(method, i)));
                    }
                }
            }
        }
        return List.copyOf(byEvent.values());
    }

    /// The types of events that something in the program listens to.
    private static Set<String> heard(Program program) {
        var heard = new TreeSet<String>();
        for (var entry : program.declsByKey.values()) {
            var declaration = entry.decl();
            if (entry.unit().isTest()) {
                continue;
            }
            for (var annotation : declaration.annotations()) {
                if (LISTENS.contains(annotation.fqName())
                        || annotation.metaAnnotationFqNames().stream().anyMatch(LISTENS::contains)) {
                    // `PayloadApplicationEvent<Paid>`
                    declaration.params().forEach(p -> TypeNames.collectTypeNames(p.type(), heard::add));
                    // `@EventListener({Paid.class, Sent.class})`
                    annotation
                            .settings()
                            .forEach(s -> program.declsByKey.values().stream()
                                    .filter(d -> s.contains(d.decl().name() + ".class"))
                                    .forEach(d -> heard.add(d.decl().key())));
                }
            }
            // `@Bean ApplicationListener<Paid> listener() { return e -> ...; }`
            for (var type : Arrays.asList(declaration.returnType(), declaration.fieldType())) {
                if (type != null && type.fqName().endsWith("ApplicationListener")) {
                    TypeNames.collectTypeNames(type, heard::add);
                }
            }
            if (declaration.name().equals("onApplicationEvent")) {
                declaration.params().forEach(p -> TypeNames.collectTypeNames(p.type(), heard::add));
            }
        }
        return heard;
    }

    private static Finding.Item finding(Program program, Rules.Rule rule, Method method, String type, Pos pos) {
        var name = "`" + Program.simpleName(type) + "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(type)
                .message("nothing listens to " + name + ", so publishing it does nothing")
                .pos(pos)
                .evidence(List.of(
                        "`" + program.flow().nameOf(method) + "` publishes it",
                        "no `@EventListener` and no `ApplicationListener` takes " + name + " or one of its supertypes"))
                .fix("write the listener that is missing, or stop publishing the event")
                .legitIf("a program that uses this one listens — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

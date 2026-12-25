package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports templates and messages that the code asks for by name and that no file of the program has.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class MissingResourceRule {
    private static final Pattern PAGE = Pattern.compile("[^:$.]+");
    private static final String VIEW = "org.springframework.web.servlet.ModelAndView#";
    /// Without a text for the case that the key is missing, these throw an exception.
    private static final List<String> MESSAGES = List.of(
            "org.springframework.context.MessageSource#getMessage(java.lang.String,java.lang.Object[],java.util.Locale)",
            "org.springframework.context.support.MessageSourceAccessor#getMessage(java.lang.String)",
            "org.springframework.context.support.MessageSourceAccessor#getMessage(java.lang.String,java.lang.Object[])",
            "org.springframework.context.support.MessageSourceAccessor#getMessage(java.lang.String,java.util.Locale)");

    private final Program program;
    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final Map<String, Finding.Item> findings = new TreeMap<>();
    /// Whether the code names one that exists.
    private boolean isUsed;

    /// Reports handlers whose page does not exist.
    public static List<Finding.Item> templates(Program program, Rules.Rule rule) {
        var check = new MissingResourceRule(program, program.flow(), rule);
        if (program.facts.resources().templates().isEmpty()
                || check.hasSetting(".prefix")
                || check.hasSetting(".template-loader-path")
                || check.hasType("org.springframework.web.servlet.ViewResolver", "org.springframework.web.servlet.View")
                || check.calls("setPrefix", "setTemplateLoaderPath")) {
            return List.of();
        }
        for (var method : check.flow.reportableMethods()) {
            var isPage = check.returnsPage(method);
            for (var i : method.code()) {
                if (i.op() == Op.NEW && i.symbol().startsWith(VIEW + "<init>(java.lang.String")) {
                    check.checkTemplate(method, i, i.arg(0));
                } else if (i.op() == Op.CALL && i.symbol().startsWith(VIEW + "setViewName(")) {
                    check.checkTemplate(method, i, i.arg(1));
                } else if (isPage && i.op() == Op.RETURN && !i.args().isEmpty()) {
                    check.checkTemplate(method, i, i.arg(0));
                }
            }
        }
        return check.result();
    }

    /// Reports keys of messages that are in no `.properties` file.
    public static List<Finding.Item> messages(Program program, Rules.Rule rule) {
        var check = new MissingResourceRule(program, program.flow(), rule);
        var known = program.facts.resources().messages();
        if (known.isEmpty()
                || check.hasSetting("use-code-as-default-message")
                || check.hasType("org.springframework.context.MessageSource")
                || check.calls("setUseCodeAsDefaultMessage")) {
            return List.of();
        }
        for (var method : check.flow.reportableMethods()) {
            for (var at = 0; at < method.code().size(); at++) {
                var i = method.code().get(at);
                // Whoever catches the exception has another text at hand.
                if (i.op() == Op.CALL
                        && MESSAGES.stream().anyMatch(i.symbol()::startsWith)
                        && method.handlersAt(at).stream().noneMatch(h -> method.canReturnFrom(h.handler()))) {
                    for (var text : check.flow.textsFor(method, i, i.arg(1))) {
                        check.isUsed |= known.contains(text.value());
                        if (!known.contains(text.value())) {
                            check.add(
                                    text,
                                    "no file has the message `" + text.value()
                                            + "`, so this throws `NoSuchMessageException`",
                                    check.flow.callName(i) + " gets the key" + check.flow.through(text),
                                    "add the key to `messages.properties`");
                        }
                    }
                }
            }
        }
        return check.result();
    }

    /// If the code uses nothing of what is there, it is there for something else, such as mails.
    private List<Finding.Item> result() {
        return isUsed ? List.copyOf(findings.values()) : List.of();
    }

    private boolean hasSetting(String end) {
        return program.facts.config().stream()
                .anyMatch(e -> e.key().startsWith("spring.")
                        && e.key().endsWith(end)
                        && !e.key().contains("redis"));
    }

    private boolean hasType(String... supertypes) {
        return flow.program().types().stream()
                .filter(t -> t.isInProgram())
                .anyMatch(t -> Stream.of(supertypes)
                        .anyMatch(s -> flow.program().supertypes(t.name()).contains(s)));
    }

    private boolean calls(String... names) {
        return flow.program().methods().stream()
                .flatMap(m -> m.code().stream())
                .anyMatch(i -> i.isCall()
                        && i.symbol().startsWith("org.")
                        && List.of(names).contains(i.name()));
    }

    /// Whether the text that the method returns is the name of a page.
    private boolean returnsPage(Method method) {
        Predicate<AnnotationFact> isBody = a -> a.simpleName().equals("ResponseBody")
                || a.metaAnnotationFqNames().stream().anyMatch(m -> m.endsWith(".ResponseBody"));
        return method.returnType().equals("java.lang.String")
                && flow.components()
                        .has(
                                method.key(),
                                a -> a.fqName().startsWith("org.springframework.web.bind.annotation.")
                                        && (a.simpleName().endsWith("Mapping")
                                                || a.simpleName().equals("ExceptionHandler")))
                && flow.components()
                        .has(
                                method.owner(),
                                a -> Set.of("Controller", "ControllerAdvice").contains(a.simpleName()))
                && !flow.components().has(method.key(), isBody)
                && !flow.components().has(method.owner(), isBody);
    }

    private void checkTemplate(Method method, Instruction user, int name) {
        for (var text : flow.textsFor(method, user, name)) {
            // `settings :: list` is a part of the page `settings`.
            var page = text.value().replaceFirst("\\s*::.*", "").strip().replaceFirst("^/", "");
            var isThere = program.facts.resources().templates().contains(page);
            isUsed |= isThere;
            // Spring Boot has a page `error` of its own, and `index.html` is a file outside of the templates.
            if (!isThere && PAGE.matcher(page).matches() && !page.equals("error")) {
                add(
                        text,
                        "there is no template `" + page + "`, so this page ends in an error",
                        "`" + flow.nameOf(method) + "` answers with it",
                        isPath("/" + page)
                                ? "go to the page with this path: `redirect:/" + page + "`"
                                : "add the file `templates/" + page + ".html`, or correct the name");
            }
        }
    }

    /// Whether a handler has this path, so that only `redirect:` is missing.
    private boolean isPath(String path) {
        return program.prodDecls.stream()
                .flatMap(e -> e.decl().annotations().stream())
                .filter(a -> a.simpleName().endsWith("Mapping"))
                .anyMatch(a -> a.stringArgs().contains(path));
    }

    private void add(CodeFlow.Text text, String message, String user, String fix) {
        findings.putIfAbsent(
                text.method().key() + "#" + text.value(),
                Finding.Item.builder()
                        .rule(rule)
                        .key(text.method().key() + "#" + text.value())
                        .message(message)
                        .pos(flow.posOf(text.method(), text.at()))
                        .evidence(List.of(user, "nothing looks for the file before somebody asks for it"))
                        .fix(fix)
                        .legitIf("the file comes from somewhere else — suppress with `" + rule.suppression() + "`")
                        .build());
    }
}

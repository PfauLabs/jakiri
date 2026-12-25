package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Taint;
import io.pfaulabs.deslop.jvm.flow.Taint.Danger;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reports calls that act on text from a request or an archive which nothing has checked.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class UntrustedInputRule {
    private static final int MAX_STEPS = 5;

    private final CodeFlow flow;
    private final Rules.Rule rule;
    private final String message;
    private final String fix;

    public static List<Finding.Item> sqlInjection(Program program, Rules.Rule rule) {
        return new UntrustedInputRule(
                        program.flow(),
                        rule,
                        "%s becomes a part of the SQL statement, so that a caller can change what it does",
                        "pass the value as a parameter (`?` or `:name`); compare names of columns with a fixed list")
                .check(Danger.SQL);
    }

    public static List<Finding.Item> pathTraversal(Program program, Rules.Rule rule) {
        return new UntrustedInputRule(
                        program.flow(),
                        rule,
                        "%s decides which file this is, and `../` in it leads out of the folder",
                        "`normalize()` the whole path and check that it still `startsWith` the folder")
                .check(Danger.PATH);
    }

    public static List<Finding.Item> commandInjection(Program program, Rules.Rule rule) {
        return new UntrustedInputRule(
                        program.flow(),
                        rule,
                        "%s becomes a part of the code that runs here",
                        "start the program without a shell and pass each argument on its own; compare the program with a fixed list")
                .check(Danger.COMMAND);
    }

    public static List<Finding.Item> requestForgery(Program program, Rules.Rule rule) {
        return new UntrustedInputRule(
                        program.flow(),
                        rule,
                        "%s decides which server is asked, which may be one inside of your network",
                        "compare the host with a fixed list before the request")
                .check(Danger.REQUEST);
    }

    public static List<Finding.Item> openRedirect(Program program, Rules.Rule rule) {
        return new UntrustedInputRule(
                        program.flow(),
                        rule,
                        "%s decides where the browser goes next, which may be the page of someone else",
                        "only redirect to paths of this server, or compare the host with a fixed list")
                .check(Danger.REDIRECT);
    }

    public static List<Finding.Item> xmlEntities(Program program, Rules.Rule rule) {
        return new UntrustedInputRule(
                        program.flow(),
                        rule,
                        "%s is read as XML that may name files of this server, which end up in the result",
                        "`factory.setFeature(\"http://apache.org/xml/features/disallow-doctype-decl\", true)`")
                .check(Danger.XML);
    }

    public static List<Finding.Item> unsafeDeserialization(Program program, Rules.Rule rule) {
        return new UntrustedInputRule(
                        program.flow(),
                        rule,
                        "%s chooses which classes are created here, and some of them run commands",
                        "read JSON into a class of your own, or set an `ObjectInputFilter` with the classes that you expect")
                .check(Danger.OBJECT);
    }

    /// The names of settings that keep an XML parser from loading what the document names, wherever they are written.
    private static final Pattern SAFE_SETTING =
            Pattern.compile("(?i).*(?:disallow-doctype|external-(?:general|parameter)"
                    + "|load-external|secure-processing|supportdtd|supportingexternalentities|accessexternal).*");

    /// Constants, methods of the program and setters of the parsers that say the same, and limits for the classes of
    /// objects. A `UserEntity` nearby says nothing about the parser.
    private static final Pattern SAFE_NAME =
            Pattern.compile(".*[#.](?:[A-Z_]*(?:ENTIT|DTD|DOCTYPE|SECURE_PROCESSING)[A-Z_]*|resolveEntity"
                    + "|\\w*(?:[eE]xternal|[eE]xpand)\\w*(?:Entit|D[tT][dD]|Doctype)\\w*)(?:\\(.*)?"
                    + "|(?:javax\\.xml|org\\.(?:dom4j|jdom2?|xml))\\..*#set\\w*(?:Entit|DTD)\\w*\\(.*"
                    + "|(?i:.*(?:objectinputfilter|allowtypes).*)");

    /// Whether the parser at the end of the way was set up to be safe, here or where it comes from.
    private boolean isHardened(Taint.Flow found) {
        var near = new ArrayList<Method>(List.of(found.method()));
        for (var depth = 0; depth < 3; depth++) {
            for (var method : List.copyOf(near)) {
                for (var i : method.code()) {
                    near.addAll(flow.functions().startedBy(method, i));
                    if (i.op() == Op.GET_FIELD) {
                        flow.functions().writtenTo(i.symbol()).stream()
                                .flatMap(o -> flow.program().allTargets(o).stream())
                                .forEach(near::add);
                    }
                }
            }
            near = new ArrayList<>(new LinkedHashSet<>(near));
        }
        return near.stream().anyMatch(m -> m.code().stream().anyMatch(i -> isSafeSetting(m, i)));
    }

    private boolean isSafeSetting(Method method, Instruction i) {
        if (SAFE_SETTING.matcher(i.symbol()).matches()
                || SAFE_NAME.matcher(i.symbol()).matches()) {
            return true;
        }
        // The name of the setting may be in a constant of the program.
        var texts = i.op() == Op.GET_FIELD && i.args().isEmpty() ? flow.strings(method, i.to()) : null;
        return texts != null
                && texts.stream().anyMatch(t -> SAFE_SETTING.matcher(t).matches());
    }

    private List<Finding.Item> check(Danger danger) {
        var findings = new ArrayList<Finding.Item>();
        var occurrences = new OccurrenceCounter();
        var places = new TreeSet<String>();
        for (var found : flow.taint().flows()) {
            // One check where the text comes in is enough for all the places that it gets to.
            var place = found.source().method().key() + " " + found.source().register();
            var isParser = danger == Danger.XML || danger == Danger.OBJECT;
            // A safe parser helps all requests that lead to it, but each SQL statement has to be changed on its own.
            var end = isParser ? found.method().key() + " at " + found.sink().start() : place;
            if (found.danger() == danger
                    && flow.isReportable(found.method())
                    && !(isParser && isHardened(found))
                    && !places.contains(end)
                    && !places.contains(place)) {
                places.add(place);
                places.add(end);
                findings.add(finding(found, occurrences));
            }
        }
        return findings;
    }

    private Finding.Item finding(Taint.Flow found, OccurrenceCounter occurrences) {
        var source = found.source();
        var evidence = new ArrayList<String>();
        var isParameter = source.at() == Instruction.NONE;
        var name = isParameter
                ? flow.valueName(source.method(), source.register())
                : flow.callName(source.method().code().get(source.at()));
        evidence.add(
                isParameter
                        ? name + " comes from the request to `" + flow.nameOf(source.method()) + "`"
                                + flow.at(source.method())
                        : name
                                + (source.isWriteOnly()
                                        ? " returns what the archive says"
                                        : " returns what the client sent")
                                + flow.at(
                                        source.method(), source.method().code().get(source.at())));
        evidence.addAll(
                flow.describeCalls(found.through().stream().limit(MAX_STEPS).toList()));
        return Finding.Item.builder()
                .rule(rule)
                .key(occurrences.nextKey(
                        found.method().key() + "#" + found.sink().symbol()))
                .message(message.formatted(name))
                .pos(flow.posOf(found.method(), found.sink()))
                .evidence(evidence)
                .fix(fix)
                .legitIf("only people who may do this anyway can get here — suppress with `" + rule.suppression() + "`")
                .build();
    }
}

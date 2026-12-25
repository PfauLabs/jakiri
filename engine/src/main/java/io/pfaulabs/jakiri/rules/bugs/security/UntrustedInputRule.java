package io.pfaulabs.jakiri.rules.bugs.security;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Taint;
import io.pfaulabs.deslop.jvm.flow.Taint.Danger;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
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

    private List<Finding.Item> check(Danger danger) {
        var findings = new ArrayList<Finding.Item>();
        var occurrences = new OccurrenceCounter();
        var places = new TreeSet<String>();
        for (var found : flow.taint().flows()) {
            // One check where the text comes in is enough for all the places that it gets to.
            var place = found.source().method().key() + " " + found.source().register();
            if (found.danger() == danger && flow.isReportable(found.method()) && places.add(place)) {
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

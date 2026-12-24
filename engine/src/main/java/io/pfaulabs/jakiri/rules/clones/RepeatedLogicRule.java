package io.pfaulabs.jakiri.rules.clones;

import static io.pfaulabs.jakiri.rules.clones.Difference.NONE;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Reach;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.clones.Difference.Need;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** Reports code that was copied and then changed, and code that writes out what a method already does. */
public final class RepeatedLogicRule {
    private static final Pattern VERSION = Pattern.compile("(?i)v\\d+(_\\d+)*");
    private static final int MAX_DIFFERENCES = 4;
    private static final int MAX_NAMES = 6;
    /** Two implementations of a library method have to share this much. */
    private static final int MIN_LIBRARY_WEIGHT = 30;

    private final Program program;
    private final Rules.Rule rule;
    private final Reach reach;
    private final Homes homes;
    private final List<Finding.Item> findings = new ArrayList<>();
    /** The findings that each method is in already, by number. */
    private final Map<Code, Set<Integer>> told = new HashMap<>();

    private int findingCount;

    private RepeatedLogicRule(Program program, Rules.Rule rule) {
        this.program = program;
        this.rule = rule;
        this.reach = new Reach(program);
        this.homes = new Homes(program, reach);
    }

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        return new RepeatedLogicRule(program, rule).run();
    }

    private List<Finding.Item> run() {
        var codes = Code.of(program).stream()
                .filter(code -> !SemanticCloneRule.isDeprecated(program, code.decl()))
                .toList();
        for (var copies : ExactCopies.find(codes)) {
            // The other rule leaves siblings alone, since neither override can take the place of the other.
            if (copies.stream().allMatch(c -> c.decl().overriddenKeys().isEmpty())) {
                tell(copies);
                continue;
            }
            for (var a : copies) {
                copies.stream()
                        .filter(b -> a.compareTo(b) < 0 && !SemanticCloneRule.isSiblingOverridePair(a.decl(), b.decl()))
                        .forEach(b -> tell(List.of(a, b)));
            }
        }
        var pairs = Candidates.find(codes).stream()
                .filter(pair -> !pair[0].contains(pair[1]) && !pair[1].contains(pair[0]))
                .toList();
        findRepeats(pairs);
        findFamilies(pairs);
        findBlocks(pairs);
        return List.copyOf(findings);
    }

    private void findRepeats(List<Code[]> pairs) {
        // The largest method that a host repeats is the one to call.
        var largest = new TreeMap<Code, Repeats.Repeat>();
        for (var pair : pairs) {
            keepLargest(largest, repeat(pair[0], pair[1]));
            keepLargest(largest, repeat(pair[1], pair[0]));
        }
        var byHelper = new TreeMap<Code, List<Repeats.Repeat>>();
        for (var repeat : largest.values()) {
            // Two methods that repeat each other are one finding.
            var back = largest.get(repeat.helper());
            if (back == null
                    || !back.helper().equals(repeat.host())
                    || repeat.host().compareTo(repeat.helper()) > 0) {
                byHelper.computeIfAbsent(repeat.helper(), k -> new ArrayList<>())
                        .add(repeat);
            }
        }
        byHelper.forEach(this::reportRepeats);
    }

    private static void keepLargest(Map<Code, Repeats.Repeat> largest, Repeats.@Nullable Repeat repeat) {
        if (repeat != null) {
            largest.merge(
                    repeat.host(),
                    repeat,
                    (x, y) -> y.helper().weight(Code.ROOT) > x.helper().weight(Code.ROOT) ? y : x);
        }
    }

    private Repeats.@Nullable Repeat repeat(Code helper, Code host) {
        return isNew(helper, host) && Repeats.isWorthCalling(helper) && canCall(host, helper)
                ? Repeats.find(helper, host)
                : null;
    }

    private void reportRepeats(Code helper, List<Repeats.Repeat> repeats) {
        var codes = new ArrayList<Code>();
        codes.add(helper);
        repeats.forEach(repeat -> codes.add(repeat.host()));
        tell(codes);
        var names = names(codes);
        var evidence = new ArrayList<String>();
        evidence.add(helper.decl().pos().location() + ": " + names.getFirst());
        for (var i = 0; i < repeats.size(); i++) {
            var repeat = repeats.get(i);
            var host = repeat.host();
            var arguments = repeat.arguments().entrySet().stream()
                    .map(e -> argument(helper, e.getKey(), host, e.getValue()))
                    .collect(Collectors.joining(", "));
            evidence.add(place(new Blocks.Place(host, repeat.first(), repeat.last()), names.get(i + 1)) + " can be `"
                    + helper.decl().name() + "(" + arguments + ")`");
        }
        var host = codes.get(1);
        var isVisible = codes.stream().skip(1).allMatch(c -> reach.canCall(c.decl(), helper.decl()));
        report(
                host,
                "repeat:" + keys(codes),
                listed(names.subList(1, names.size())) + (repeats.size() == 1 ? " writes" : " write") + " out what "
                        + names.getFirst() + " does",
                evidence,
                "call " + names.getFirst() + " there"
                        + (isVisible ? "" : ", and make it visible to the code that needs it"));
    }

    private String argument(Code helper, int parameter, Code host, int at) {
        var target = helper.decl();
        var isAmbiguous = host.kind(at).equals("NULL_LITERAL")
                && program.declsByOwner.getOrDefault(target.ownerKey(), List.of()).stream()
                        .map(Program.DeclEntry::decl)
                        .anyMatch(d -> !d.key().equals(target.key())
                                && d.name().equals(target.name())
                                && d.params().size() == target.params().size());
        return (isAmbiguous ? "(" + Code.shortType(helper.node(parameter + 1).type()) + ") " : "")
                + host.expression(at);
    }

    /** The host could call the helper if it was visible, and the call would run this very code. */
    private boolean canCall(Code host, Code helper) {
        var target = helper.decl();
        var caller = host.decl();
        var isOwn = reach.isSubtype(caller.ownerKey(), target.ownerKey());
        var ours = helper.fact().header();
        var theirs = host.fact().header();
        return reach.canUse(host.entry.unit(), helper.entry.unit())
                && (ours.typeBounds().isEmpty() || ours.typeBounds().equals(theirs.typeBounds()))
                && (ours.thrown().isEmpty() || ours.thrown().equals(theirs.thrown()))
                && !SemanticCloneRule.hasConflictingExternalTypeOrigin(program, host, helper)
                && (target.isStatic() || (isOwn && !caller.isStatic() && !helper.isOverridden()));
    }

    private void findFamilies(List<Code[]> pairs) {
        var fresh = pairs.stream().filter(pair -> isNew(pair[0], pair[1])).toList();
        for (var family : Families.find(fresh, this::mayShare)) {
            var codes = family.codes();
            var places = Families.places(family);
            var home = homes.of(codes, new Blocks.Place(family.first(), Code.ROOT, Code.ROOT), places);
            if (home == null) {
                continue;
            }
            tell(codes);
            var names = names(codes);
            var evidence = new ArrayList<String>();
            evidence.add(family.weight() + " expressions are the same in all of them");
            for (var i = 0; i < family.others().size(); i++) {
                var member = family.others().get(i);
                evidence.add(member.code().decl().pos().location() + ": " + names.get(i + 1)
                        + differences(family.first(), member)
                        + (member.reordersParameters() ? ", and takes its parameters in another order" : ""));
            }
            report(
                    family.first(),
                    "family:" + keys(codes),
                    listed(names) + " are the same code"
                            + (places.isEmpty()
                                    ? ""
                                    : " but for " + (places.size() == 1 ? "1 place" : places.size() + " places")),
                    evidence,
                    "write the code once, as a method in " + home
                            + parameters(family, places, home)
                            + ", and call it from each");
        }
    }

    private void findBlocks(List<Code[]> pairs) {
        var runs = new ArrayList<Blocks.Run>();
        for (var pair : pairs) {
            var run = isNew(pair[0], pair[1]) && mayShare(List.of(pair)) ? Blocks.find(pair[0], pair[1]) : null;
            if (run != null) {
                runs.add(run);
            }
        }
        for (var cluster : Blocks.cluster(runs, this::mayShare)) {
            var codes = cluster.codes();
            var first = cluster.first();
            // The same places as for whole methods, with what every other method has there.
            var family = new Families.Family(
                    first.code(),
                    cluster.runs().stream()
                            .map(run -> new Families.Member(run.b().code(), run.differences(), run.weight(), false))
                            .toList());
            var places = Families.places(family);
            var home = homes.of(codes, first, places);
            if (home == null) {
                continue;
            }
            var names = names(codes);
            var evidence = new ArrayList<String>();
            evidence.add(place(first, names.getFirst()));
            for (var i = 0; i < cluster.runs().size(); i++) {
                var run = cluster.runs().get(i);
                evidence.add(place(run.b(), names.get(i + 1))
                        + differences(first.code(), family.others().get(i)));
            }
            for (var part : cluster.parts()) {
                evidence.add(place(part, "`" + part.code() + "`") + " are a part of them");
            }
            report(
                    first.code(),
                    "block:" + keys(codes),
                    listed(names) + " share " + (first.lines() == 1 ? "1 line" : first.lines() + " lines") + " of code",
                    evidence,
                    "move the statements into a method in " + home + parameters(family, places, home)
                            + ", and call it from each");
        }
    }

    private static String differences(Code first, Families.Member other) {
        return other.differences().isEmpty() ? "" : " has " + describe(first, other.code(), other.differences());
    }

    private static String place(Blocks.Place place, String name) {
        var lines = place.lines() == 1 ? "line " + place.line() : "lines " + place.line() + "-" + place.endLine();
        return place.code().decl().pos().file() + ":" + place.line() + ": " + lines + " in " + name;
    }

    /** The names of the methods, with the types of their parameters where two have the same name. */
    private static List<String> names(List<Code> codes) {
        return codes.stream()
                .map(code -> {
                    var isOverloaded = codes.stream()
                            .anyMatch(c -> !c.equals(code)
                                    && c.decl().fqName().equals(code.decl().fqName()));
                    var key = code.decl().key();
                    return "`" + code + (isOverloaded ? Code.shortType(key.substring(key.indexOf('('))) : "") + "`";
                })
                .toList();
    }

    private static String listed(List<String> names) {
        var shown = names.stream().limit(MAX_NAMES).collect(Collectors.joining(", "));
        return names.size() > MAX_NAMES ? shown + " and " + (names.size() - MAX_NAMES) + " more" : shown;
    }

    private static String keys(List<Code> codes) {
        return codes.stream().map(c -> c.decl().key()).sorted().collect(Collectors.joining(","));
    }

    private boolean isNew(Code a, Code b) {
        return Collections.disjoint(told.getOrDefault(a, Set.of()), told.getOrDefault(b, Set.of()));
    }

    private void tell(List<Code> codes) {
        findingCount++;
        codes.forEach(code -> told.computeIfAbsent(code, k -> new HashSet<>()).add(findingCount));
    }

    /** One method can take the place of all of them without breaking what keeps them apart. */
    private boolean mayShare(List<Code> codes) {
        var last = codes.getLast();
        return codes.subList(0, codes.size() - 1).stream().allMatch(code -> mayShare(code, last))
                && homes.module(codes) != null;
    }

    private boolean mayShare(Code a, Code b) {
        return !SemanticCloneRule.hasConflictingExternalTypeOrigin(program, a, b)
                && a.fact().header().lock().equals(b.fact().header().lock())
                && (a.weight(Code.ROOT) >= MIN_LIBRARY_WEIGHT || !implementTheSameLibraryMethod(a, b))
                && !areVersions(a.decl().fqName(), b.decl().fqName());
    }

    /** A library asks for both, so they are alike to begin with. */
    private boolean implementTheSameLibraryMethod(Code a, Code b) {
        return a.decl().overriddenKeys().stream()
                .anyMatch(key -> b.decl().overriddenKeys().contains(key) && !program.declsByKey.containsKey(key));
    }

    /** {@code api.v1.Parser.parse} next to {@code api.v2.Parser.parse}. */
    private static boolean areVersions(String a, String b) {
        return !a.equals(b)
                && VERSION.matcher(a).replaceAll("v").equals(VERSION.matcher(b).replaceAll("v"));
    }

    private static String describe(Code a, Code b, List<Difference> differences) {
        // Overloads of a method have the same name.
        var texts = new LinkedHashSet<String>();
        for (var difference : differences) {
            texts.add(describe(a, b, difference));
        }
        var shown = texts.stream().limit(MAX_DIFFERENCES).collect(Collectors.joining(", "));
        return texts.size() > MAX_DIFFERENCES ? shown + " and " + (texts.size() - MAX_DIFFERENCES) + " more" : shown;
    }

    private static String describe(Code a, Code b, Difference difference) {
        if (difference.a() == NONE) {
            return "one more step at line " + b.node(difference.b()).line();
        }
        if (difference.b() == NONE) {
            return "no step like line " + a.node(difference.a()).line();
        }
        var ours = shown(a, difference.a(), difference.need());
        var theirs = shown(b, difference.b(), difference.need());
        if (!theirs.equals(ours)) {
            return theirs + " for " + ours;
        }
        if (b.isLiteral(difference.b())) {
            return "another text at line " + b.node(difference.b()).line();
        }
        var owner = b.owner(difference.b());
        if (owner.isEmpty() || (a.isOnThis(difference.a()) && b.isOnThis(difference.b()))) {
            return theirs + " of its own";
        }
        return owner.equals(a.owner(difference.a()))
                ? "another overload of " + theirs
                : theirs + " of `" + owner + "` for the one of `" + a.owner(difference.a()) + "`";
    }

    private static String shown(Code code, int at, Need need) {
        var node = code.node(at);
        if (need == Need.TYPE) {
            return "`" + Code.shortType(node.type().isEmpty() ? node.label() : node.type()) + "`";
        }
        var text = code.text(at, "");
        return text.isEmpty() ? "other code at line " + node.line() : "`" + text + "`";
    }

    /** What the shared method would take for the places where the copies differ. */
    private static String parameters(Families.Family family, List<Difference> places, String home) {
        var a = family.first();
        var texts = new LinkedHashSet<String>();
        for (var place : places) {
            texts.add(
                    switch (place.need()) {
                        case VALUE ->
                            "a parameter of type `" + valueType(family, place) + "` for " + choice(family, place);
                        case TYPE -> "a type parameter for " + choice(family, place);
                        case FUNCTION -> "a function for " + choice(family, place);
                        case LIKE_MEMBER -> "an interface with " + shown(a, place.a(), place.need());
                        case OWN_STATE -> "the field " + shown(a, place.a(), place.need());
                        case OWN_MEMBER ->
                            (home.equals(Homes.SUPERCLASS) ? "an abstract " : "a parameter for ")
                                    + shown(a, place.a(), place.need());
                        case STEP, IMPOSSIBLE ->
                            "a flag for the step "
                                    + (place.a() == NONE
                                            ? "that `" + a.decl().name() + "` lacks"
                                            : "at line " + a.node(place.a()).line());
                    });
        }
        return texts.isEmpty() ? "" : " with " + String.join(", ", texts);
    }

    private static String valueType(Families.Family family, Difference place) {
        return family.others().stream()
                .flatMap(other -> other.differences().stream()
                        .filter(d -> d.a() == place.a() && d.b() != NONE)
                        .flatMap(d -> Stream.of(
                                family.first().targetType(d.a()), other.code().targetType(d.b()))))
                .filter(type -> !type.equals("null"))
                .map(Code::shortType)
                .findFirst()
                .orElse("Object");
    }

    private static String choice(Families.Family family, Difference place) {
        var texts = new LinkedHashSet<String>();
        texts.add(shown(family.first(), place.a(), place.need()));
        for (var other : family.others()) {
            other.differences().stream()
                    .filter(d -> d.a() == place.a() && d.need() == place.need() && d.b() != NONE)
                    .forEach(d -> texts.add(shown(other.code(), d.b(), d.need())));
        }
        return texts.stream().limit(MAX_DIFFERENCES).collect(Collectors.joining(" / "));
    }

    private void report(Code at, String key, String message, List<String> evidence, String fix) {
        findings.add(Finding.Item.builder()
                .rule(rule)
                .key(key)
                .message(message)
                .pos(at.decl().pos())
                .evidence(evidence.size() > MAX_NAMES + 1 ? evidence.subList(0, MAX_NAMES + 1) : evidence)
                .fix(fix)
                .legitIf(
                        "the code is alike by chance and each copy will change for reasons of its own — suppress with `"
                                + rule.suppression() + "`")
                .build());
    }
}

package io.pfaulabs.jakiri.rules.exceptions;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.rules.OccurrenceCounter;
import io.pfaulabs.jakiri.semantic.Facts.MessageMatchFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.ThrowFact;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Reports production `catch` branches that distinguish project exceptions by matching
/// `getMessage()` prose when a reachable project `throw` (within 6 call hops) produces
/// a matching message literal.
@UtilityClass
public final class StringlyMatchedExceptionRule {
    private static final int MAX_HOPS = 6;

    private record Hop(String declKey, int depth) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var matches = new ArrayList<MessageMatchFact>();
        for (var u : program.facts.units()) {
            if (u.isTest()) continue;
            for (var mm : u.messageMatches()) {
                if (program.isProductionFile(mm.matchPos().file())) {
                    matches.add(mm);
                }
            }
        }
        if (matches.isEmpty()) {
            return List.of();
        }
        matches.sort(Comparator.comparing(MessageMatchFact::matchPos)
                .thenComparing(MessageMatchFact::matchMethod)
                .thenComparing(MessageMatchFact::needle));

        var resolver = new Resolver(program);
        var occurrences = new OccurrenceCounter();
        var findings = new ArrayList<Finding.Item>();
        for (var mm : matches) {
            var matched = resolver.findMatchingThrow(mm);
            if (matched == null) continue;

            var originLabel = describeDecl(program, matched.fromDeclKey());
            var baseKey = mm.matchPos().file() + "#" + (mm.fromDeclKey() != null ? mm.fromDeclKey() : "") + "#"
                    + mm.matchMethod() + ":" + mm.needle();
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(occurrences.nextKey(baseKey))
                    .message("distinguishes exceptions from `" + originLabel + "` by matching message text `\""
                            + mm.needle() + "\"` with `" + mm.matchMethod() + "`")
                    .pos(mm.matchPos())
                    .evidence(
                            List.of(
                                    "matches thrown message at " + matched.pos().location(),
                                    "exception messages are prose for humans: rewording the message silently breaks this catch branch"))
                    .fix("throw a dedicated exception subclass (or expose an enum/code field) from `" + originLabel
                            + "` and match on type or code instead of message text")
                    .legitIf(
                            "the exception text originates outside this project and exposes no type or code — suppress with `"
                                    + rule.suppression() + "`")
                    .build());
        }
        return List.copyOf(findings);
    }

    private static final class Resolver {
        private final Program program;
        private final Map<String, List<ThrowFact>> throwsByDecl = new HashMap<>();
        private final Map<String, Set<String>> calleesByDecl = new HashMap<>();

        Resolver(Program program) {
            this.program = program;
            for (var u : program.facts.units()) {
                if (u.isTest()) continue;
                for (var tf : u.throwSites()) {
                    if (tf.fromDeclKey() != null) {
                        throwsByDecl
                                .computeIfAbsent(tf.fromDeclKey(), k -> new ArrayList<>())
                                .add(tf);
                    }
                }
                for (var ref : u.references()) {
                    if (ref.fromDeclKey() != null
                            && (ref.kind() == RefKind.CALL
                                    || ref.kind() == RefKind.NEW
                                    || ref.kind() == RefKind.METHOD_REF)) {
                        calleesByDecl
                                .computeIfAbsent(ref.fromDeclKey(), k -> new TreeSet<>())
                                .add(ref.targetKey());
                    }
                }
            }
            for (var list : throwsByDecl.values()) {
                list.sort(Comparator.comparing(ThrowFact::pos));
            }
        }

        @Nullable ThrowFact findMatchingThrow(MessageMatchFact mm) {
            Pattern compiledRegex = null;
            if (mm.matchMethod().equals("matches")) {
                try {
                    var flags = mm.caseInsensitive() ? Pattern.CASE_INSENSITIVE : 0;
                    compiledRegex = Pattern.compile(mm.needle(), flags);
                } catch (PatternSyntaxException ignored) {
                    return null;
                }
            }
            var needle = mm.caseInsensitive() ? mm.needle().toLowerCase(Locale.ROOT) : mm.needle();

            var directThrows = mm.tryDirectThrows();
            if (directThrows.size() > 1) {
                directThrows = new ArrayList<>(directThrows);
                directThrows.sort(Comparator.comparing(ThrowFact::pos));
            }
            for (var tf : directThrows) {
                if (matchesThrow(mm, needle, compiledRegex, tf)) return tf;
            }

            var queue = new ArrayDeque<Hop>();
            var visited = new HashSet<String>();
            for (var callee : mm.tryCalleeKeys()) {
                enqueueWithOverrides(callee, 1, visited, queue);
            }

            while (!queue.isEmpty()) {
                var cur = queue.poll();
                for (var tf : throwsByDecl.getOrDefault(cur.declKey(), List.of())) {
                    if (matchesThrow(mm, needle, compiledRegex, tf)) return tf;
                }
                if (cur.depth() >= MAX_HOPS) continue;
                for (var next : calleesByDecl.getOrDefault(cur.declKey(), Set.of())) {
                    enqueueWithOverrides(next, cur.depth() + 1, visited, queue);
                }
            }
            return null;
        }

        private void enqueueWithOverrides(String key, int depth, Set<String> visited, ArrayDeque<Hop> queue) {
            if (!program.declsByKey.containsKey(key)) {
                return;
            }
            if (visited.add(key)) {
                queue.add(new Hop(key, depth));
            }
            for (var ov : program.overridesBySuperKey.getOrDefault(key, Set.of())) {
                if (program.declsByKey.containsKey(ov) && visited.add(ov)) {
                    queue.add(new Hop(ov, depth));
                }
            }
        }
    }

    private static boolean matchesThrow(
            MessageMatchFact mm, String needle, @Nullable Pattern compiledRegex, ThrowFact tf) {
        var parts = tf.literalParts();
        if (parts.isEmpty()) return false;
        var joined = String.join("", parts);
        var normJoined = mm.caseInsensitive() ? joined.toLowerCase(Locale.ROOT) : joined;
        var first = mm.caseInsensitive() ? parts.getFirst().toLowerCase(Locale.ROOT) : parts.getFirst();
        var last = mm.caseInsensitive() ? parts.getLast().toLowerCase(Locale.ROOT) : parts.getLast();

        return switch (mm.matchMethod()) {
            case "contains", "indexOf", "lastIndexOf" -> normJoined.contains(needle);
            case "startsWith" -> first.startsWith(needle);
            case "endsWith" -> last.endsWith(needle);
            case "equals", "equalsIgnoreCase" -> normJoined.equals(needle);
            case "matches" ->
                compiledRegex != null && compiledRegex.matcher(joined).matches();
            default -> false;
        };
    }

    private static String describeDecl(Program program, @Nullable String declKey) {
        if (declKey == null) return "this try block";
        var de = program.declsByKey.get(declKey);
        return de != null ? de.decl().fqName() : declKey;
    }
}

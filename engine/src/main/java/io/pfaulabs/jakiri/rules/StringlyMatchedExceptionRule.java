package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.MessageMatchFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.ThrowFact;
import java.util.ArrayDeque;
import java.util.ArrayList;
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

/**
 * Reports production {@code catch} branches that distinguish project exceptions by matching
 * {@code getMessage()} prose when a reachable project {@code throw} (within 6 call hops) produces
 * a matching message literal.
 */
@UtilityClass
public final class StringlyMatchedExceptionRule {
    private static final int MAX_HOPS = 6;

    public static List<Finding.Item> check(Program program) {
        var hasMessageMatches = program.facts.units().stream()
                .anyMatch(u -> !u.isTest() && !u.messageMatches().isEmpty());
        if (!hasMessageMatches) {
            return List.of();
        }
        var rule = Rules.require("stringly-matched-exception");

        var throwsByDecl = new HashMap<String, List<ThrowFact>>();
        var calleesByDecl = new HashMap<String, Set<String>>();
        for (var u : program.facts.units()) {
            if (u.isTest()) continue;
            for (var tf : u.throwSites()) {
                if (tf.fromDeclKey() != null) {
                    throwsByDecl.computeIfAbsent(tf.fromDeclKey(), k -> new ArrayList<>()).add(tf);
                }
            }
            for (var ref : u.references()) {
                if (ref.fromDeclKey() != null && ref.targetKey() != null
                        && (ref.kind() == RefKind.CALL || ref.kind() == RefKind.NEW || ref.kind() == RefKind.METHOD_REF)) {
                    calleesByDecl.computeIfAbsent(ref.fromDeclKey(), k -> new TreeSet<>()).add(ref.targetKey());
                }
            }
        }

        var findings = new ArrayList<Finding.Item>();
        for (var u : program.facts.units()) {
            if (u.isTest()) continue;
            for (var mm : u.messageMatches()) {
                if (!program.isProductionFile(mm.matchPos().file())) continue;

                var matched = findMatchingThrow(program, mm, throwsByDecl, calleesByDecl);
                if (matched == null) continue;

                var originLabel = describeDecl(program, matched.fromDeclKey());
                var key = mm.matchPos().file() + "#" + (mm.fromDeclKey() != null ? mm.fromDeclKey() : "")
                        + "#" + mm.matchMethod() + ":" + mm.needle();
                findings.add(new Finding.Item(
                        rule,
                        key,
                        "distinguishes exceptions from `" + originLabel + "` by matching message text `\""
                                + mm.needle() + "\"` with `" + mm.matchMethod() + "`",
                        mm.matchPos(),
                        List.of(
                                "matches thrown message at " + matched.pos().file() + ":" + matched.pos().line() + ":" + matched.pos().column(),
                                "exception messages are prose for humans: rewording the message silently breaks this catch branch"
                        ),
                        "throw a dedicated exception subclass (or expose an enum/code field) from `"
                                + originLabel + "` and match on type or code instead of message text",
                        "the exception text originates outside this project and exposes no type or code — suppress with `"
                                + rule.suppression() + "`",
                        null
                ));
            }
        }
        return findings;
    }

    private static ThrowFact findMatchingThrow(
            Program program,
            MessageMatchFact mm,
            Map<String, List<ThrowFact>> throwsByDecl,
            Map<String, Set<String>> calleesByDecl
    ) {
        Pattern compiledRegex = null;
        if ("matches".equals(mm.matchMethod())) {
            try {
                var flags = mm.caseInsensitive() ? Pattern.CASE_INSENSITIVE : 0;
                compiledRegex = Pattern.compile(mm.needle(), flags);
            } catch (PatternSyntaxException ignored) {
                return null;
            }
        }
        var needle = mm.caseInsensitive() ? mm.needle().toLowerCase(Locale.ROOT) : mm.needle();

        for (var tf : mm.tryDirectThrows()) {
            if (matchesThrow(mm, needle, compiledRegex, tf)) return tf;
        }

        var queue = new ArrayDeque<Hop>();
        var visited = new HashSet<String>();
        for (var callee : mm.tryCalleeKeys()) {
            enqueueWithOverrides(program, callee, 1, visited, queue);
        }

        while (!queue.isEmpty()) {
            var cur = queue.poll();
            for (var tf : throwsByDecl.getOrDefault(cur.declKey(), List.of())) {
                if (matchesThrow(mm, needle, compiledRegex, tf)) return tf;
            }
            if (cur.depth() >= MAX_HOPS) continue;
            for (var next : calleesByDecl.getOrDefault(cur.declKey(), Set.of())) {
                enqueueWithOverrides(program, next, cur.depth() + 1, visited, queue);
            }
        }
        return null;
    }

    private static void enqueueWithOverrides(
            Program program,
            String key,
            int depth,
            Set<String> visited,
            ArrayDeque<Hop> queue
    ) {
        if (program.declsByKey.containsKey(key) && visited.add(key)) {
            queue.add(new Hop(key, depth));
        }
        for (var ov : program.overridesBySuperKey.getOrDefault(key, Set.of())) {
            if (program.declsByKey.containsKey(ov) && visited.add(ov)) {
                queue.add(new Hop(ov, depth));
            }
        }
    }

    private static boolean matchesThrow(MessageMatchFact mm, String needle, Pattern compiledRegex, ThrowFact tf) {
        var parts = tf.literalParts();
        if (parts.isEmpty()) return false;
        var joined = String.join("", parts);
        var normJoined = mm.caseInsensitive() ? joined.toLowerCase(Locale.ROOT) : joined;
        var first = mm.caseInsensitive() ? parts.get(0).toLowerCase(Locale.ROOT) : parts.get(0);
        var last = mm.caseInsensitive() ? parts.get(parts.size() - 1).toLowerCase(Locale.ROOT) : parts.get(parts.size() - 1);

        return switch (mm.matchMethod()) {
            case "contains", "indexOf", "lastIndexOf" -> normJoined.contains(needle);
            case "startsWith" -> first.startsWith(needle);
            case "endsWith" -> last.endsWith(needle);
            case "equals", "equalsIgnoreCase" -> normJoined.equals(needle);
            case "matches" -> compiledRegex != null && compiledRegex.matcher(joined).matches();
            default -> false;
        };
    }

    private static String describeDecl(Program program, String declKey) {
        if (declKey == null) return "this try block";
        var de = program.declsByKey.get(declKey);
        return de != null ? de.decl().fqName() : declKey;
    }

    private record Hop(String declKey, int depth) {}
}

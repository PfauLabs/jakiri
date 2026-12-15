package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.MessageMatchFact;
import io.github.onemorelint.jakiri.semantic.Facts.RefKind;
import io.github.onemorelint.jakiri.semantic.Facts.ThrowFact;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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
        var rule = Rules.require("stringly-matched-exception");

        var throwsByDecl = new TreeMap<String, List<ThrowFact>>();
        var calleesByDecl = new TreeMap<String, Set<String>>();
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
                var fe = program.filesByPath.get(mm.file());
                if (fe != null && (fe.file().isTestFile() || fe.file().isGenerated())) continue;

                var matched = findMatchingThrow(program, mm, throwsByDecl, calleesByDecl);
                if (matched == null) continue;

                var originLabel = describeDecl(program, matched.fromDeclKey());
                var key = mm.file() + "#" + (mm.fromDeclKey() != null ? mm.fromDeclKey() : "")
                        + "#" + mm.matchMethod() + ":" + mm.needle();
                findings.add(new Finding.Item(
                        rule,
                        key,
                        "distinguishes exceptions from `" + originLabel + "` by matching message text `\""
                                + mm.needle() + "\"` with `" + mm.matchMethod() + "`",
                        mm.matchPos(),
                        List.of(
                                "matches thrown message at " + matched.file() + ":" + matched.pos().line() + ":" + matched.pos().column(),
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
        for (var tf : mm.tryDirectThrows()) {
            if (matchesThrow(mm, tf)) return tf;
        }

        var queue = new ArrayDeque<Hop>();
        var visited = new TreeSet<String>();
        for (var callee : mm.tryCalleeKeys()) {
            enqueueWithOverrides(program, callee, 1, visited, queue);
        }

        while (!queue.isEmpty()) {
            var cur = queue.poll();
            for (var tf : throwsByDecl.getOrDefault(cur.declKey(), List.of())) {
                if (matchesThrow(mm, tf)) return tf;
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

    private static boolean matchesThrow(MessageMatchFact mm, ThrowFact tf) {
        var parts = tf.literalParts();
        if (parts.isEmpty()) return false;
        var needle = mm.caseInsensitive() ? mm.needle().toLowerCase(Locale.ROOT) : mm.needle();
        var joined = String.join("", parts);
        var normJoined = mm.caseInsensitive() ? joined.toLowerCase(Locale.ROOT) : joined;
        var first = mm.caseInsensitive() ? parts.get(0).toLowerCase(Locale.ROOT) : parts.get(0);
        var last = mm.caseInsensitive() ? parts.get(parts.size() - 1).toLowerCase(Locale.ROOT) : parts.get(parts.size() - 1);

        return switch (mm.matchMethod()) {
            case "contains", "indexOf", "lastIndexOf" -> {
                if (normJoined.contains(needle)) yield true;
                for (var p : parts) {
                    var np = mm.caseInsensitive() ? p.toLowerCase(Locale.ROOT) : p;
                    if (np.contains(needle)) yield true;
                }
                yield false;
            }
            case "startsWith" -> first.startsWith(needle);
            case "endsWith" -> last.endsWith(needle);
            case "equals", "equalsIgnoreCase" -> normJoined.equals(needle);
            case "matches" -> {
                try {
                    var flags = mm.caseInsensitive() ? Pattern.CASE_INSENSITIVE : 0;
                    yield Pattern.compile(mm.needle(), flags).matcher(joined).find();
                } catch (PatternSyntaxException ignored) {
                    yield false;
                }
            }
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

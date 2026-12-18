package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.FixEdits.SourceCache;
import io.pfaulabs.jakiri.FixEdits.Span;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.JavacExtractor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Verifies candidate autofix batches against an incremental {@link JavacExtractor.Session} using
 * error-guided suspect peeling followed by recursive bisection and a relevance-filtered retry pass.
 */
@RequiredArgsConstructor
final class FixVerifier {
    private static final int MAX_PEEL_ROUNDS = 6;
    private static final Pattern ERROR_LOC_PATTERN = Pattern.compile("^([^:]+):\\d+:\\d+:\\s*(.*)$", Pattern.DOTALL);
    private static final Pattern IDENT_PATTERN = Pattern.compile("\\b([A-Za-z_$][A-Za-z0-9_$]{1,})\\b");
    private static final Pattern CONSTRUCTOR_ERROR_PATTERN = Pattern.compile(
            "(?:\\bconstructor\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\s+in\\s+(?:class|enum|record)\\s+([A-Za-z_$][A-Za-z0-9_$.]*)(?:<[^\\n]*?>)?\\s+cannot be applied\\b)"
                    + "|(?:\\bno suitable constructor found for\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\b)");
    private static final Pattern STRICT_SYMBOL_PATTERN = Pattern.compile(
            "(?:symbol:\\s*(?:class|interface|enum|record|method|variable|constructor)\\s+([A-Za-z_$][A-Za-z0-9_$]*))"
                    + "|(?:\\b([A-Za-z_$][A-Za-z0-9_$]*)\\s+is not public in\\b)"
                    + "|(?:\\b([A-Za-z_$][A-Za-z0-9_$]*)(?:\\([^)]*\\))?\\s+has (?:private|protected) access in\\s+([A-Za-z_$][A-Za-z0-9_$.]*))"
                    + "|(?:\\b(?:constructor|method)\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\s+in\\s+(?:class|interface|enum|record)\\s+([A-Za-z_$][A-Za-z0-9_$.]*)(?:<[^\\n]*?>)?\\s+cannot be applied\\b)"
                    + "|(?:\\bno suitable (?:constructor|method) found for\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\b)"
                    + "|(?:\\bdoes not override abstract method\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\([^)]*\\)\\s+in\\s+([A-Za-z_$][A-Za-z0-9_$.]*))"
                    + "|(?:\\bclass\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\s+is public, should be declared in\\b)");
    private static final Set<String> ERROR_NOISE_TOKENS = Set.of(
            "error",
            "cannot",
            "find",
            "symbol",
            "location",
            "class",
            "interface",
            "enum",
            "record",
            "method",
            "variable",
            "constructor",
            "package",
            "public",
            "private",
            "protected",
            "static",
            "final",
            "abstract",
            "void",
            "return",
            "type",
            "types",
            "incompatible",
            "from",
            "outside",
            "access",
            "has",
            "not",
            "is",
            "in",
            "be",
            "accessed",
            "override",
            "does",
            "java",
            "lang",
            "util",
            "Object",
            "String",
            "Integer",
            "Long",
            "Boolean",
            "List",
            "Map",
            "Set",
            "Optional");

    record MatchProfile(
            Set<String> memberTokens, Set<String> ownerTokens, boolean affectsConstructor, boolean canFixCallerError) {
        static final MatchProfile SUPPRESSION = new MatchProfile(Set.of(), Set.of(), false, false);
    }

    record Candidate(
            int order, String ruleName, String label, boolean isSuppression, List<Span> spans, MatchProfile match) {}

    record RejectedCandidate(Candidate candidate, String error, int keptCountAtRejection) {}

    record Stats(int peelRounds, int bisectSplits, int retriedCandidates) {}

    record Result(List<Candidate> kept, List<RejectedCandidate> rejected, Stats stats) {}

    private record ErrorClues(
            Set<String> files, Set<String> constructorTypes, Set<String> strictTokens, Set<String> wideTokens) {}

    private final JavacExtractor.Session session;
    private final SourceCache sourceCache;
    private int peelRounds;
    private int bisectSplits;
    private int retriedCandidates;

    Result verify(List<Candidate> chosen) {
        var kept = new ArrayList<Candidate>();
        var rejected = new ArrayList<RejectedCandidate>();
        if (chosen.isEmpty()) {
            return new Result(kept, rejected, new Stats(0, 0, 0));
        }
        verifyWithPeeling(chosen, List.of(), null, kept, rejected);
        if (!kept.isEmpty() && !rejected.isEmpty()) {
            var finalKeptSize = kept.size();
            var retryBatch = new ArrayList<Candidate>();
            var permanentRejected = new ArrayList<RejectedCandidate>();
            for (var r : rejected) {
                if (r.keptCountAtRejection() < finalKeptSize
                        && isRetryRelevant(r, kept.subList(r.keptCountAtRejection(), finalKeptSize))) {
                    retryBatch.add(r.candidate());
                } else {
                    permanentRejected.add(r);
                }
            }
            if (!retryBatch.isEmpty()) {
                retriedCandidates += retryBatch.size();
                var retryKept = new ArrayList<Candidate>();
                var retryRejected = new ArrayList<RejectedCandidate>();
                verifyWithPeeling(retryBatch, kept, null, retryKept, retryRejected);
                kept.addAll(retryKept);
                permanentRejected.addAll(retryRejected);
                permanentRejected.sort(
                        Comparator.comparingInt(r -> r.candidate().order()));
                rejected = permanentRejected;
            }
        }
        return new Result(kept, rejected, new Stats(peelRounds, bisectSplits, retriedCandidates));
    }

    static MatchProfile buildMatchProfile(Program program, Finding.Item f, List<Span> spans) {
        var memberTokens = new TreeSet<String>();
        var ownerTokens = new TreeSet<String>();
        var declKey = switch (f.autofix()) {
            case Finding.DeleteDecl del -> del.declKey();
            case Finding.DeleteWriteOnly dwo -> dwo.fieldKey();
            case Finding.StripNullable ignored -> stripContractSuffix(f.key());
            case Finding.NarrowVisibility ignored -> f.key();
            case null -> null;
        };
        var affectsConstructor = f.autofix() instanceof Finding.DeleteWriteOnly;
        var canFixCallerError =
                f.autofix() instanceof Finding.DeleteDecl || f.autofix() instanceof Finding.DeleteWriteOnly;
        if (declKey != null) {
            var entry = program.declsByKey.get(declKey);
            if (entry != null) {
                var decl = entry.decl();
                addToken(memberTokens, decl.name());
                if (f.autofix() instanceof Finding.DeleteDecl
                        && (decl.kind() == DeclKind.CONSTRUCTOR || decl.kind() == DeclKind.FIELD)) {
                    affectsConstructor = true;
                }
                if (decl.ownerFqName() != null) {
                    addToken(ownerTokens, Program.simpleName(decl.ownerFqName()));
                }
            }
        }
        for (var sp : spans) {
            var rel = sp.relPath();
            var slash = rel.lastIndexOf('/');
            var fileName = slash >= 0 ? rel.substring(slash + 1) : rel;
            if (fileName.endsWith(".java")) {
                addToken(ownerTokens, fileName.substring(0, fileName.length() - 5));
            }
        }
        return new MatchProfile(
                Collections.unmodifiableSet(memberTokens),
                Collections.unmodifiableSet(ownerTokens),
                affectsConstructor,
                canFixCallerError);
    }

    private void verifyWithPeeling(
            List<Candidate> batch,
            List<Candidate> committed,
            @Nullable List<String> knownFailure,
            List<Candidate> keptOut,
            List<RejectedCandidate> rejectedOut) {
        var errors = knownFailure != null ? knownFailure : verifyCandidates(concat(committed, batch));
        if (errors.isEmpty()) {
            keptOut.addAll(batch);
            return;
        }
        if (batch.size() == 1) {
            rejectedOut.add(
                    new RejectedCandidate(batch.getFirst(), errors.getFirst(), committed.size() + keptOut.size()));
            return;
        }

        var initialErrors = errors;
        var remaining = batch;
        var deferredSuspects = new ArrayList<Candidate>();
        for (var round = 0; round < MAX_PEEL_ROUNDS && remaining.size() > 2; round++) {
            var clues = extractErrorClues(errors);
            var suspects = selectSuspects(remaining, clues);
            if (suspects.isEmpty() || suspects.size() == remaining.size()) {
                break;
            }
            peelRounds++;
            var suspectOrders = HashSet.<Integer>newHashSet(suspects.size());
            for (var s : suspects) {
                suspectOrders.add(s.order());
            }
            var clean = new ArrayList<Candidate>(remaining.size() - suspects.size());
            for (var c : remaining) {
                if (!suspectOrders.contains(c.order())) {
                    clean.add(c);
                }
            }
            deferredSuspects.addAll(suspects);
            remaining = clean;

            errors = verifyCandidates(concat(committed, remaining));
            if (errors.isEmpty()) {
                keptOut.addAll(remaining);
                remaining = List.of();
                break;
            }
        }

        if (!remaining.isEmpty()) {
            bisectKeep(remaining, committed, errors, keptOut, rejectedOut);
        }
        if (!deferredSuspects.isEmpty()) {
            deferredSuspects.sort(Comparator.comparingInt(Candidate::order));
            var withKept = concat(committed, keptOut);
            // If every non-deferred candidate was kept, withKept ∪ deferredSuspects equals the
            // exact batch that already failed with initialErrors — no redundant compile needed.
            var exactUnionFailed = keptOut.size() == batch.size() - deferredSuspects.size();
            if (deferredSuspects.size() == 1 && exactUnionFailed) {
                rejectedOut.add(
                        new RejectedCandidate(deferredSuspects.getFirst(), initialErrors.getFirst(), withKept.size()));
                return;
            }
            var keptSuspects = new ArrayList<Candidate>();
            var deferredKnownFailure = exactUnionFailed ? initialErrors : null;
            bisectKeep(deferredSuspects, withKept, deferredKnownFailure, keptSuspects, rejectedOut);
            keptOut.addAll(keptSuspects);
        }
    }

    private void bisectKeep(
            List<Candidate> batch,
            List<Candidate> committed,
            @Nullable List<String> knownFailure,
            List<Candidate> keptOut,
            List<RejectedCandidate> rejectedOut) {
        var errors = knownFailure != null ? knownFailure : verifyCandidates(concat(committed, batch));
        if (errors.isEmpty()) {
            keptOut.addAll(batch);
            return;
        }
        if (batch.size() == 1) {
            rejectedOut.add(
                    new RejectedCandidate(batch.getFirst(), errors.getFirst(), committed.size() + keptOut.size()));
            return;
        }
        bisectSplits++;
        var mid = batch.size() / 2;
        var left = batch.subList(0, mid);
        var right = batch.subList(mid, batch.size());

        var keptLeft = new ArrayList<Candidate>();
        bisectKeep(left, committed, null, keptLeft, rejectedOut);
        keptOut.addAll(keptLeft);

        var withLeft = concat(committed, keptLeft);
        var rightKnownFailure = keptLeft.size() == left.size() ? errors : null;
        bisectKeep(right, withLeft, rightKnownFailure, keptOut, rejectedOut);
    }

    private List<String> verifyCandidates(List<Candidate> candidates) {
        try {
            var spans = candidates.stream().flatMap(c -> c.spans().stream()).toList();
            var draft = FixEdits.applyEdits(sourceCache, spans);
            return session.diagnoseAndCommit(draft.overrides(), draft.deletedFiles());
        } catch (IOException e) {
            return List.of("I/O error during fix verification: " + e.getMessage());
        }
    }

    private static boolean isRetryRelevant(RejectedCandidate rejected, List<Candidate> newlyKept) {
        var clues = extractErrorClues(List.of(rejected.error()));
        if (clues.files().isEmpty()) {
            return false;
        }
        for (var kept : newlyKept) {
            if (!kept.match().canFixCallerError()) {
                continue;
            }
            for (var sp : kept.spans()) {
                if (clues.files().contains(sp.relPath())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ErrorClues extractErrorClues(List<String> errors) {
        var files = new TreeSet<String>();
        var constructorTypes = new TreeSet<String>();
        var strictTokens = new TreeSet<String>();
        var wideTokens = new TreeSet<String>();
        for (var err : errors) {
            var locMatcher = ERROR_LOC_PATTERN.matcher(err);
            var body = err;
            if (locMatcher.matches()) {
                files.add(locMatcher.group(1).replace('\\', '/'));
                body = locMatcher.group(2);
            }
            extractPatternTokens(CONSTRUCTOR_ERROR_PATTERN, body, constructorTypes);
            extractPatternTokens(STRICT_SYMBOL_PATTERN, body, strictTokens);
            var identMatcher = IDENT_PATTERN.matcher(body);
            while (identMatcher.find()) {
                addToken(wideTokens, identMatcher.group(1));
            }
        }
        return new ErrorClues(files, constructorTypes, strictTokens, wideTokens);
    }

    private static void extractPatternTokens(Pattern pattern, String body, Set<String> out) {
        var matcher = pattern.matcher(body);
        while (matcher.find()) {
            for (var g = 1; g <= matcher.groupCount(); g++) {
                var val = matcher.group(g);
                if (val != null) {
                    var dot = val.lastIndexOf('.');
                    addToken(out, dot >= 0 ? val.substring(dot + 1) : val);
                }
            }
        }
    }

    private static List<Candidate> selectSuspects(List<Candidate> remaining, ErrorClues clues) {
        if (!clues.constructorTypes().isEmpty()) {
            var ctorSuspects = new ArrayList<Candidate>();
            for (var c : remaining) {
                if (c.match().affectsConstructor() && matchesTokens(c.match(), clues.constructorTypes())) {
                    ctorSuspects.add(c);
                }
            }
            if (!ctorSuspects.isEmpty() && ctorSuspects.size() < remaining.size()) {
                return ctorSuspects;
            }
        }
        if (!clues.strictTokens().isEmpty()) {
            var exactMember = new ArrayList<Candidate>();
            for (var c : remaining) {
                if (intersects(c.match().memberTokens(), clues.strictTokens())) {
                    exactMember.add(c);
                }
            }
            if (!exactMember.isEmpty() && exactMember.size() < remaining.size()) {
                return exactMember;
            }
        }
        var strict = filterSuspects(remaining, clues.files(), clues.strictTokens());
        if (!strict.isEmpty() && strict.size() < remaining.size()) {
            return strict;
        }
        var wide = filterSuspects(remaining, clues.files(), clues.wideTokens());
        if (!wide.isEmpty() && wide.size() < remaining.size()) {
            return wide;
        }
        return filterSuspects(remaining, clues.files(), Set.of());
    }

    private static List<Candidate> filterSuspects(
            List<Candidate> candidates, Set<String> errorFiles, Set<String> errorTokens) {
        var suspects = new ArrayList<Candidate>();
        for (var c : candidates) {
            if (matchesError(c, errorFiles, errorTokens)) {
                suspects.add(c);
            }
        }
        return suspects;
    }

    private static boolean matchesError(Candidate c, Set<String> errorFiles, Set<String> errorTokens) {
        for (var sp : c.spans()) {
            if (errorFiles.contains(sp.relPath())) {
                return true;
            }
        }
        return !errorTokens.isEmpty() && matchesTokens(c.match(), errorTokens);
    }

    private static boolean matchesTokens(MatchProfile match, Set<String> errorTokens) {
        return intersects(match.memberTokens(), errorTokens) || intersects(match.ownerTokens(), errorTokens);
    }

    private static boolean intersects(Set<String> candidateTokens, Set<String> targetTokens) {
        for (var tok : candidateTokens) {
            if (targetTokens.contains(tok)) {
                return true;
            }
        }
        return false;
    }

    private static List<Candidate> concat(List<Candidate> first, List<Candidate> second) {
        if (first.isEmpty()) return second;
        if (second.isEmpty()) return first;
        var out = new ArrayList<Candidate>(first.size() + second.size());
        out.addAll(first);
        out.addAll(second);
        return out;
    }

    private static String stripContractSuffix(String key) {
        var paramIdx = key.indexOf("#param:");
        if (paramIdx > 0) {
            return key.substring(0, paramIdx);
        }
        if (key.endsWith("#return")) {
            return key.substring(0, key.length() - "#return".length());
        }
        return key;
    }

    private static void addToken(Set<String> out, String token) {
        if (token != null && token.length() >= 2 && !ERROR_NOISE_TOKENS.contains(token)) {
            out.add(token);
        }
    }
}

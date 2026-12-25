package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.FixEdits.DraftResult;
import io.pfaulabs.jakiri.FixEdits.SourceCache;
import io.pfaulabs.jakiri.FixEdits.Span;
import io.pfaulabs.jakiri.FixVerifier.Candidate;
import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.CompilationException;
import io.pfaulabs.jakiri.semantic.Facts;
import io.pfaulabs.jakiri.semantic.JavacExtractor;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Mechanical autofixer (`jakiri fix`) matching the OneMoreLint safety contract:
/// clean git worktree required (unless `--allow-dirty`), deterministic rule priority,
/// overlap/containment handling, in-memory javac verification via [FixVerifier],
/// and `--dry-run` support without modifying disk.
@UtilityClass
final class Fix {
    private static final List<String> FIX_ORDER =
            List.of(Rules.UNWIRED_CODE, Rules.WRITE_ONLY_STATE, Rules.OVERWIDE_CONTRACT, Rules.OVERWIDE_VISIBILITY);

    private enum Conflict {
        COMPATIBLE,
        CONTAINED,
        OVERLAP
    }

    record BrokenCandidate(String label, String error) {}

    record FixTimings(
            long extractMs,
            long analyzeMs,
            long verifyMs,
            long reextractMs,
            JavacExtractor.Session.CompileStats compileStats,
            FixVerifier.Stats verifyStats) {}

    record FixSummary(
            boolean dryRun,
            int fixedFindings,
            int removedSuppressions,
            int touchedFiles,
            Map<String, Integer> fixedByRule,
            List<BrokenCandidate> broken,
            List<String> unmatched,
            Finding.Report left,
            FixTimings timings) {
        static FixSummary unchanged(
                boolean dryRun,
                List<BrokenCandidate> broken,
                List<String> unmatched,
                Finding.Report left,
                FixTimings timings) {
            return new FixSummary(dryRun, 0, 0, 0, Map.of(), broken, unmatched, left, timings);
        }
    }

    static FixSummary run(
            Path projectRoot,
            BuildModel model,
            Configuration config,
            Set<String> selectedRules,
            @Nullable Set<String> baselineFingerprints,
            boolean dryRun,
            boolean allowDirty) {
        if (!allowDirty) {
            GitWorktreeGuard.requireCleanTree(projectRoot);
        }

        var models = Config.resolveModels(projectRoot, config);
        var extractStart = System.nanoTime();
        var session = JavacExtractor.openSession(model, models.semanticModels());
        var extractMs = elapsedMs(extractStart);

        var analyzeStart = System.nanoTime();
        var initial =
                Analyzer.analyzeFacts(session.initialFacts(), models, config, selectedRules, baselineFingerprints);
        var analyzeMs = elapsedMs(analyzeStart);

        var sourceCache = new SourceCache(projectRoot, buildFileCharsets(model, initial.program()));
        var planned = new ArrayList<Candidate>();
        var unmatched = new ArrayList<String>();
        planCandidates(initial.program(), initial.report(), sourceCache, planned, unmatched);

        var chosen = resolveConflicts(planned, unmatched);
        var verifyStart = System.nanoTime();
        var verification = new FixVerifier(session, sourceCache).verify(chosen);
        var verifyMs = elapsedMs(verifyStart);

        var kept = verification.kept();
        var broken = new ArrayList<>(verification.rejected().stream()
                .map(r -> new BrokenCandidate(r.candidate().label(), r.error()))
                .toList());
        var verifyStats = verification.stats();
        if (kept.isEmpty()) {
            var timings = new FixTimings(extractMs, analyzeMs, verifyMs, 0, session.compileStats(), verifyStats);
            return FixSummary.unchanged(dryRun, broken, unmatched, initial.report(), timings);
        }

        // Re-extract (and full-unit verify) BEFORE writing to disk. If file-level incremental
        // verification ever missed an exotic whole-unit error, fall back to full-unit verification.
        var finalDraft = applyKeptEdits(sourceCache, kept);
        var reextractStart = System.nanoTime();
        Facts.ProgramFacts afterFacts;
        try {
            afterFacts = session.reextract(finalDraft.overrides(), finalDraft.deletedFiles());
        } catch (CompilationException ignored) {
            session.disableIncrementalVerify();
            var fallbackStart = System.nanoTime();
            var fallback = new FixVerifier(session, sourceCache).verify(kept);
            verifyMs += elapsedMs(fallbackStart);
            verifyStats = new FixVerifier.Stats(
                    verifyStats.peelRounds() + fallback.stats().peelRounds(),
                    verifyStats.bisectSplits() + fallback.stats().bisectSplits(),
                    verifyStats.retriedCandidates() + fallback.stats().retriedCandidates());
            kept = fallback.kept();
            for (var r : fallback.rejected()) {
                broken.add(new BrokenCandidate(r.candidate().label(), r.error()));
            }
            if (kept.isEmpty()) {
                var timings = new FixTimings(extractMs, analyzeMs, verifyMs, 0, session.compileStats(), verifyStats);
                return FixSummary.unchanged(dryRun, broken, unmatched, initial.report(), timings);
            }
            finalDraft = applyKeptEdits(sourceCache, kept);
            reextractStart = System.nanoTime();
            afterFacts = session.reextract(finalDraft.overrides(), finalDraft.deletedFiles());
        }
        var after = Analyzer.analyzeFacts(afterFacts, models, config, selectedRules, baselineFingerprints);
        var reextractMs = elapsedMs(reextractStart);
        if (!dryRun) {
            writeDraftToDisk(finalDraft);
        }
        var timings = new FixTimings(extractMs, analyzeMs, verifyMs, reextractMs, session.compileStats(), verifyStats);
        return buildSummary(dryRun, kept, finalDraft, broken, unmatched, after.report(), timings);
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private static List<Candidate> resolveConflicts(List<Candidate> planned, List<String> unmatched) {
        var chosen = new ArrayList<Candidate>();
        var takenByFile = new HashMap<String, List<Span>>();
        for (var c : planned) {
            switch (checkConflict(c.spans(), takenByFile)) {
                case COMPATIBLE -> {
                    chosen.add(c);
                    for (var sp : c.spans()) {
                        takenByFile
                                .computeIfAbsent(sp.relPath(), k -> new ArrayList<>())
                                .add(sp);
                    }
                }
                case CONTAINED -> {
                    // Subsumed by an earlier enclosing deletion; skip silently.
                }
                case OVERLAP -> unmatched.add(c.label());
            }
        }
        return chosen;
    }

    private static DraftResult applyKeptEdits(SourceCache sourceCache, List<Candidate> kept) {
        try {
            var keptSpans = kept.stream().flatMap(c -> c.spans().stream()).toList();
            return FixEdits.applyEdits(sourceCache, keptSpans);
        } catch (IOException e) {
            throw new ToolError("failed to apply fix edits: " + e.getMessage(), e);
        }
    }

    private static FixSummary buildSummary(
            boolean dryRun,
            List<Candidate> kept,
            DraftResult finalDraft,
            List<BrokenCandidate> broken,
            List<String> unmatched,
            Finding.Report leftReport,
            FixTimings timings) {
        var fixedByRule = new TreeMap<String, Integer>();
        var fixedCount = 0;
        var removedSup = 0;
        for (var c : kept) {
            if (c.isSuppression()) {
                removedSup++;
            } else {
                fixedCount++;
                fixedByRule.merge(c.ruleName(), 1, Integer::sum);
            }
        }
        var touchedFiles =
                finalDraft.overrides().size() + finalDraft.deletedFiles().size();
        return new FixSummary(
                dryRun, fixedCount, removedSup, touchedFiles, fixedByRule, broken, unmatched, leftReport, timings);
    }

    static String render(FixSummary summary) {
        var sb = new StringBuilder();
        var verb = summary.dryRun() ? "would fix" : "fixed";
        var remVerb = summary.dryRun() ? "would remove" : "removed";

        if (summary.fixedFindings() > 0) {
            sb.append("jakiri: ")
                    .append(verb)
                    .append(' ')
                    .append(summary.fixedFindings())
                    .append(summary.fixedFindings() == 1 ? " finding" : " findings")
                    .append(" in ")
                    .append(summary.touchedFiles())
                    .append(summary.touchedFiles() == 1 ? " file" : " files")
                    .append('\n');
            appendRuleCounts(sb, summary.fixedByRule());
        }
        if (summary.removedSuppressions() > 0) {
            sb.append("jakiri: ")
                    .append(remVerb)
                    .append(' ')
                    .append(summary.removedSuppressions())
                    .append(summary.removedSuppressions() == 1 ? " unused suppression" : " unused suppressions")
                    .append('\n');
        }
        if (!summary.broken().isEmpty()) {
            sb.append("jakiri: left ")
                    .append(summary.broken().size())
                    .append(" fixable finding(s) as they were: the fix broke the build\n");
            for (var b : summary.broken()) {
                sb.append("  ").append(b.label()).append(": ").append(b.error()).append('\n');
            }
        }
        if (!summary.unmatched().isEmpty()) {
            sb.append("jakiri: left ")
                    .append(summary.unmatched().size())
                    .append(" fixable finding(s) as they were: overlapping edits or unsupported shape\n");
            for (var u : summary.unmatched()) {
                sb.append("  ").append(u).append('\n');
            }
        }

        var leftCount = summary.left().findings().size();
        if (leftCount == 0) {
            sb.append("jakiri: no findings left\n");
        } else {
            sb.append("jakiri: ")
                    .append(leftCount)
                    .append(leftCount == 1 ? " finding" : " findings")
                    .append(" left that jakiri could not fix by itself; `jakiri check` lists them\n");
            var leftByRule = new TreeMap<String, Integer>();
            for (var f : summary.left().findings()) {
                leftByRule.merge(f.rule().name(), 1, Integer::sum);
            }
            appendRuleCounts(sb, leftByRule);
        }
        return sb.toString();
    }

    private static void appendRuleCounts(StringBuilder sb, Map<String, Integer> counts) {
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> sb.append("  ")
                        .append(e.getKey())
                        .append(": ")
                        .append(e.getValue())
                        .append('\n'));
    }

    private static Map<String, Charset> buildFileCharsets(BuildModel model, Program program) {
        var unitCharsets = new HashMap<String, Charset>();
        for (var u : model.units()) {
            unitCharsets.put(u.unitId(), parseCharset(u.encoding()));
        }
        var byFile = new HashMap<String, Charset>();
        for (var e : program.filesByPath.entrySet()) {
            var cs = unitCharsets.get(e.getValue().unit().unitId());
            if (cs != null) {
                byFile.put(e.getKey(), cs);
            }
        }
        return byFile;
    }

    private static Charset parseCharset(@Nullable String encoding) {
        if (encoding == null || encoding.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(encoding.trim());
        } catch (IllegalCharsetNameException | UnsupportedCharsetException ignored) {
            return StandardCharsets.UTF_8;
        }
    }

    private static void planCandidates(
            Program program,
            Finding.Report report,
            SourceCache sourceCache,
            List<Candidate> planned,
            List<String> unmatched) {
        var fixable = new ArrayList<Finding.Item>();
        for (var f : report.findings()) {
            if (f.autofix() != null) {
                fixable.add(f);
            }
        }
        fixable.sort(Comparator.comparingInt((Finding.Item f) -> {
                    var idx = FIX_ORDER.indexOf(f.rule().name());
                    return idx >= 0 ? idx : FIX_ORDER.size();
                })
                .thenComparing(Finding.Item::pos, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Finding.Item::key));

        var order = 0;
        for (var f : fixable) {
            var label = f.pos().location() + ": " + f.rule().name() + " `" + f.key() + "`";
            try {
                var spans = buildSpansForFinding(program, sourceCache, f);
                if (spans.isEmpty()) {
                    unmatched.add(label);
                } else {
                    var profile = FixVerifier.buildMatchProfile(program, f, spans);
                    planned.add(new Candidate(order++, f.rule().name(), label, false, spans, profile));
                }
            } catch (IOException e) {
                unmatched.add(label);
            }
        }

        for (var n : report.notes()) {
            var u = n.unusedSuppression();
            if (u == null || u.isAnnotation() || n.pos() == null) {
                continue;
            }
            var pos = n.pos();
            var label = pos.location() + ": unused suppression";
            try {
                var sf = sourceCache.load(pos.file());
                var sp = FixEdits.deleteCommentDirective(pos.file(), sf.lfText(), pos);
                planned.add(new Candidate(
                        order++, "unused-suppression", label, true, List.of(sp), FixVerifier.MatchProfile.SUPPRESSION));
            } catch (IOException e) {
                unmatched.add(label);
            }
        }
    }

    private static List<Span> buildSpansForFinding(Program program, SourceCache sourceCache, Finding.Item f)
            throws IOException {
        return switch (f.autofix()) {
            case Finding.DeleteDecl del -> {
                var de = program.declsByKey.get(del.declKey());
                if (de == null) yield List.of();
                var rel = de.decl().declPos().file();
                var sf = sourceCache.load(rel);
                yield List.of(FixEdits.expandDeclarationDelete(
                        rel, sf.lfText(), de.decl().declPos(), true));
            }
            case Finding.DeleteWriteOnly dwo -> {
                var de = program.declsByKey.get(dwo.fieldKey());
                if (de == null) yield List.of();
                var spans = new ArrayList<Span>();
                var fieldFile = de.decl().declPos().file();
                var fieldSf = sourceCache.load(fieldFile);
                spans.add(FixEdits.expandDeclarationDelete(
                        fieldFile, fieldSf.lfText(), de.decl().declPos(), true));
                for (var wp : dwo.writeStatementPositions()) {
                    var wsf = sourceCache.load(wp.file());
                    spans.add(FixEdits.expandDeclarationDelete(wp.file(), wsf.lfText(), wp, false));
                }
                yield spans;
            }
            case Finding.StripNullable sn -> {
                var p = sn.nullableAnnotationPos();
                var sf = sourceCache.load(p.file());
                yield List.of(FixEdits.stripAnnotation(p.file(), sf.lfText(), p));
            }
            case Finding.NarrowVisibility nv -> {
                var p = nv.declPos();
                var sf = sourceCache.load(p.file());
                var sp = FixEdits.narrowVisibility(p.file(), sf.lfText(), p, nv.targetVisibility());
                yield sp != null ? List.of(sp) : List.of();
            }
            case Finding.Rewrite rewrite -> buildRewriteSpans(sourceCache, rewrite);
            case Finding.WrapInTry wrap -> {
                var rel = wrap.opened().file();
                var sp = TryWrapper.wrap(rel, sourceCache.load(rel).lfText(), wrap.opened());
                yield sp != null ? List.of(sp) : List.of();
            }
            case null -> List.of();
        };
    }

    /// The spans of all changes, or none if one of them does not fit the source.
    private static List<Span> buildRewriteSpans(SourceCache sourceCache, Finding.Rewrite rewrite) throws IOException {
        var spans = new ArrayList<Span>();
        for (var change : rewrite.changes()) {
            var rel = change.at().file();
            var text = sourceCache.load(rel).lfText();
            var changed = FixEdits.rewrite(rel, text, change.at(), change.find(), change.replacement());
            if (changed.isEmpty()) {
                return List.of();
            }
            spans.addAll(changed);
            for (var name : rewrite.imports()) {
                if (!ImportAdder.isKnown(text, name)) {
                    var added = ImportAdder.add(rel, text, name);
                    if (added == null) {
                        return List.of();
                    }
                    spans.add(added);
                }
            }
        }
        return List.copyOf(spans);
    }

    private static Conflict checkConflict(List<Span> candidateSpans, Map<String, List<Span>> takenByFile) {
        var allContained = true;
        for (var s : candidateSpans) {
            var fileTaken = takenByFile.get(s.relPath());
            if (fileTaken == null) {
                allContained = false;
                continue;
            }
            var containedInSome = false;
            for (var t : fileTaken) {
                if (t.isDelete() && s.start() >= t.start() && s.end() <= t.end()) {
                    containedInSome = true;
                    break;
                }
                if (s.start() < t.end() && t.start() < s.end()) {
                    return Conflict.OVERLAP;
                }
            }
            if (!containedInSome) {
                allContained = false;
            }
        }
        return allContained ? Conflict.CONTAINED : Conflict.COMPATIBLE;
    }

    private static void writeDraftToDisk(DraftResult draft) {
        try {
            for (var e : draft.overrides().entrySet()) {
                var orig = draft.touchedOriginals().get(e.getKey());
                var cs = orig != null ? orig.charset() : StandardCharsets.UTF_8;
                var out = orig != null ? orig.restoreFormatting(e.getValue()) : e.getValue();
                Files.writeString(e.getKey(), out, cs);
            }
            for (var del : draft.deletedFiles()) {
                Files.deleteIfExists(del);
            }
        } catch (IOException e) {
            for (var orig : draft.touchedOriginals().values()) {
                try {
                    Files.writeString(orig.absPath(), orig.restoreFormatting(orig.lfText()), orig.charset());
                } catch (IOException ignored) {
                    // Best-effort rollback of remaining files after a write failure.
                }
            }
            throw new ToolError("failed writing fixes to disk (rolled back): " + e.getMessage(), e);
        }
    }
}

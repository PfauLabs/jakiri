package io.github.onemorelint.jakiri;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.core.ToolError;
import io.github.onemorelint.jakiri.FixEdits.DraftResult;
import io.github.onemorelint.jakiri.FixEdits.SourceFile;
import io.github.onemorelint.jakiri.FixEdits.Span;
import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.semantic.BuildModel;
import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import io.github.onemorelint.jakiri.semantic.JavacExtractor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Mechanical autofixer ({@code jakiri fix}) matching the OneMoreLint safety contract:
 * clean git worktree required (unless {@code --allow-dirty}), deterministic rule priority,
 * overlap/containment handling, in-memory javac verification with recursive bisection,
 * and {@code --dry-run} support without modifying disk.
 */
final class Fix {
    private static final List<String> FIX_ORDER = List.of(
            "unwired-code",
            "write-only-state",
            "overwide-contract",
            "overwide-visibility"
    );

    private Fix() {}

    record BrokenCandidate(String label, String error) {}

    record FixSummary(
            boolean dryRun,
            int fixedFindings,
            int removedSuppressions,
            int touchedFiles,
            Map<String, Integer> fixedByRule,
            List<BrokenCandidate> broken,
            List<String> unmatched,
            Finding.Report left
    ) {}

    private record Candidate(
            String ruleName,
            String label,
            boolean isSuppression,
            List<Span> spans
    ) {}

    static FixSummary run(
            Path projectRoot,
            BuildModel model,
            Config config,
            Set<String> selectedRules,
            Set<String> baselineFingerprints,
            boolean dryRun,
            boolean allowDirty
    ) {
        if (!allowDirty) {
            requireCleanTree(projectRoot);
        }

        Analyzer.AnalysisResult initial = Analyzer.analyze(
                model, config, selectedRules, baselineFingerprints, Map.of(), Set.of()
        );

        Map<String, SourceFile> fileCache = new TreeMap<>();
        List<Candidate> planned = new ArrayList<>();
        List<String> unmatched = new ArrayList<>();

        planCandidates(projectRoot, initial.program(), initial.report(), fileCache, planned, unmatched);

        // Conflict resolution: drop candidates contained inside an earlier deletion, move partial overlaps to unmatched
        List<Candidate> chosen = new ArrayList<>();
        List<Span> taken = new ArrayList<>();
        for (Candidate c : planned) {
            int status = checkConflict(c.spans(), taken);
            if (status == 0) {
                chosen.add(c);
                taken.addAll(c.spans());
            } else if (status == 2) {
                unmatched.add(c.label());
            }
            // status == 1 means completely contained inside an earlier deletion -> silently dropped
        }

        // Verify with javac in memory and bisect if anything breaks compilation
        List<BrokenCandidate> broken = new ArrayList<>();
        List<Candidate> kept = new ArrayList<>();
        if (!chosen.isEmpty()) {
            bisectKeep(projectRoot, model, fileCache, chosen, List.of(), kept, broken);
        }

        DraftResult finalDraft;
        try {
            List<Span> keptSpans = kept.stream().flatMap(c -> c.spans().stream()).toList();
            finalDraft = FixEdits.applyEdits(projectRoot, fileCache, keptSpans);
        } catch (IOException e) {
            throw new ToolError("failed to apply fix edits: " + e.getMessage(), e);
        }

        if (!dryRun && !kept.isEmpty()) {
            writeDraftToDisk(finalDraft);
        }

        // Re-analyze final state (in-memory for --dry-run, on-disk after writing)
        Analyzer.AnalysisResult after = dryRun
                ? Analyzer.analyze(model, config, selectedRules, baselineFingerprints, finalDraft.overrides(), finalDraft.deletedFiles())
                : Analyzer.analyze(model, config, selectedRules, baselineFingerprints, Map.of(), Set.of());

        Map<String, Integer> fixedByRule = new TreeMap<>();
        int fixedCount = 0;
        int removedSup = 0;
        for (Candidate c : kept) {
            if (c.isSuppression()) {
                removedSup++;
            } else {
                fixedCount++;
                fixedByRule.merge(c.ruleName(), 1, Integer::sum);
            }
        }
        int touchedFiles = finalDraft.overrides().size() + finalDraft.deletedFiles().size();

        return new FixSummary(dryRun, fixedCount, removedSup, touchedFiles, fixedByRule, broken, unmatched, after.report());
    }

    static String render(FixSummary summary) {
        StringBuilder sb = new StringBuilder();
        String verb = summary.dryRun() ? "would fix" : "fixed";
        String remVerb = summary.dryRun() ? "would remove" : "removed";

        if (summary.fixedFindings() > 0) {
            sb.append("jakiri: ").append(verb).append(' ').append(summary.fixedFindings())
                    .append(summary.fixedFindings() == 1 ? " finding" : " findings")
                    .append(" in ").append(summary.touchedFiles())
                    .append(summary.touchedFiles() == 1 ? " file" : " files")
                    .append('\n');
            summary.fixedByRule().entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                            .thenComparing(Map.Entry.comparingByKey()))
                    .forEach(e -> sb.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n'));
        }
        if (summary.removedSuppressions() > 0) {
            sb.append("jakiri: ").append(remVerb).append(' ').append(summary.removedSuppressions())
                    .append(summary.removedSuppressions() == 1 ? " unused suppression" : " unused suppressions")
                    .append('\n');
        }
        if (!summary.broken().isEmpty()) {
            sb.append("jakiri: left ").append(summary.broken().size())
                    .append(" fixable finding(s) as they were: the fix broke the build\n");
            for (BrokenCandidate b : summary.broken()) {
                sb.append("  ").append(b.label()).append(": ").append(b.error()).append('\n');
            }
        }
        if (!summary.unmatched().isEmpty()) {
            sb.append("jakiri: left ").append(summary.unmatched().size())
                    .append(" fixable finding(s) as they were: overlapping edits or unsupported shape\n");
            for (String u : summary.unmatched()) {
                sb.append("  ").append(u).append('\n');
            }
        }

        int leftCount = summary.left().findings().size();
        if (leftCount == 0) {
            sb.append("jakiri: no findings left\n");
        } else {
            sb.append("jakiri: ").append(leftCount).append(leftCount == 1 ? " finding" : " findings")
                    .append(" left that jakiri could not fix by itself; `jakiri check` lists them\n");
            Map<String, Integer> leftByRule = new TreeMap<>();
            for (Finding.Item f : summary.left().findings()) {
                leftByRule.merge(f.rule().name(), 1, Integer::sum);
            }
            leftByRule.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                            .thenComparing(Map.Entry.comparingByKey()))
                    .forEach(e -> sb.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n'));
        }
        return sb.toString();
    }

    private static void planCandidates(
            Path projectRoot,
            Program program,
            Finding.Report report,
            Map<String, SourceFile> fileCache,
            List<Candidate> planned,
            List<String> unmatched
    ) {
        List<Finding.Item> fixable = new ArrayList<>();
        for (Finding.Item f : report.findings()) {
            if (f.autofix() != null) {
                fixable.add(f);
            }
        }
        fixable.sort(Comparator
                .comparingInt((Finding.Item f) -> {
                    int idx = FIX_ORDER.indexOf(f.rule().name());
                    return idx >= 0 ? idx : FIX_ORDER.size();
                })
                .thenComparing(f -> f.pos(), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Finding.Item::key));

        for (Finding.Item f : fixable) {
            String label = (f.pos() != null ? f.pos().file() + ":" + f.pos().line() + ":" + f.pos().column() + ": " : "")
                    + f.rule().name() + " `" + f.key() + "`";
            try {
                List<Span> spans = buildSpansForFinding(projectRoot, program, fileCache, f);
                if (spans.isEmpty()) {
                    unmatched.add(label);
                } else {
                    planned.add(new Candidate(f.rule().name(), label, false, spans));
                }
            } catch (IOException e) {
                unmatched.add(label);
            }
        }

        // Unused suppressions
        for (Finding.Note n : report.notes()) {
            Finding.UnusedSuppression u = n.unusedSuppression();
            if (u == null || u.isAnnotation()) {
                continue;
            }
            String label = u.pos().file() + ":" + u.pos().line() + ":" + u.pos().column() + ": unused suppression";
            try {
                SourceFile sf = loadCached(projectRoot, fileCache, u.pos().file());
                Span sp = FixEdits.deleteCommentDirective(u.pos().file(), sf.lfText(), u.pos());
                planned.add(new Candidate("unused-suppression", label, true, List.of(sp)));
            } catch (IOException e) {
                unmatched.add(label);
            }
        }
    }

    private static List<Span> buildSpansForFinding(
            Path projectRoot,
            Program program,
            Map<String, SourceFile> fileCache,
            Finding.Item f
    ) throws IOException {
        return switch (f.autofix()) {
            case Finding.DeleteDecls del -> {
                List<Span> spans = new ArrayList<>();
                for (String key : del.declKeys()) {
                    DeclEntry de = program.declsByKey.get(key);
                    if (de == null) continue;
                    String rel = de.decl().declPos().file();
                    SourceFile sf = loadCached(projectRoot, fileCache, rel);
                    spans.add(FixEdits.expandDeclarationDelete(rel, sf.lfText(), de.decl().declPos(), true));
                }
                yield spans;
            }
            case Finding.DeleteWriteOnly dwo -> {
                DeclEntry de = program.declsByKey.get(dwo.fieldKey());
                if (de == null) yield List.of();
                List<Span> spans = new ArrayList<>();
                String fieldFile = de.decl().declPos().file();
                SourceFile fieldSf = loadCached(projectRoot, fileCache, fieldFile);
                spans.add(FixEdits.expandDeclarationDelete(fieldFile, fieldSf.lfText(), de.decl().declPos(), true));
                for (Pos wp : dwo.writeStatementPositions()) {
                    SourceFile wsf = loadCached(projectRoot, fileCache, wp.file());
                    spans.add(FixEdits.expandDeclarationDelete(wp.file(), wsf.lfText(), wp, false));
                }
                yield spans;
            }
            case Finding.StripNullable sn -> {
                Pos p = sn.nullableAnnotationPos();
                SourceFile sf = loadCached(projectRoot, fileCache, p.file());
                yield List.of(FixEdits.stripAnnotation(p.file(), sf.lfText(), p));
            }
            case Finding.NarrowVisibility nv -> {
                Pos p = nv.declPos();
                SourceFile sf = loadCached(projectRoot, fileCache, p.file());
                Span sp = FixEdits.narrowVisibility(p.file(), sf.lfText(), p, nv.targetVisibility());
                yield sp != null ? List.of(sp) : List.of();
            }
            case null -> List.of();
        };
    }

    /**
     * @return 0 = compatible, 1 = completely contained inside an earlier deletion, 2 = partial overlap conflict
     */
    private static int checkConflict(List<Span> candidateSpans, List<Span> taken) {
        boolean allContained = true;
        for (Span s : candidateSpans) {
            boolean containedInSome = false;
            for (Span t : taken) {
                if (!s.relPath().equals(t.relPath())) continue;
                if (t.isDelete() && s.start() >= t.start() && s.end() <= t.end()) {
                    containedInSome = true;
                    break;
                }
                if (s.start() < t.end() && t.start() < s.end()) {
                    return 2;
                }
            }
            if (!containedInSome) {
                allContained = false;
            }
        }
        return allContained ? 1 : 0;
    }

    private static void bisectKeep(
            Path projectRoot,
            BuildModel model,
            Map<String, SourceFile> fileCache,
            List<Candidate> batch,
            List<Candidate> committed,
            List<Candidate> keptOut,
            List<BrokenCandidate> brokenOut
    ) {
        List<Candidate> trial = new ArrayList<>(committed.size() + batch.size());
        trial.addAll(committed);
        trial.addAll(batch);

        List<String> errors = verifyCandidates(projectRoot, model, fileCache, trial);
        if (errors.isEmpty()) {
            keptOut.addAll(batch);
            return;
        }
        if (batch.size() == 1) {
            brokenOut.add(new BrokenCandidate(batch.get(0).label(), errors.get(0)));
            return;
        }
        int mid = batch.size() / 2;
        List<Candidate> left = batch.subList(0, mid);
        List<Candidate> right = batch.subList(mid, batch.size());

        List<Candidate> keptLeft = new ArrayList<>();
        bisectKeep(projectRoot, model, fileCache, left, committed, keptLeft, brokenOut);
        keptOut.addAll(keptLeft);

        List<Candidate> withLeft = new ArrayList<>(committed.size() + keptLeft.size());
        withLeft.addAll(committed);
        withLeft.addAll(keptLeft);
        bisectKeep(projectRoot, model, fileCache, right, withLeft, keptOut, brokenOut);
    }

    private static List<String> verifyCandidates(
            Path projectRoot,
            BuildModel model,
            Map<String, SourceFile> fileCache,
            List<Candidate> candidates
    ) {
        try {
            List<Span> spans = candidates.stream().flatMap(c -> c.spans().stream()).toList();
            DraftResult draft = FixEdits.applyEdits(projectRoot, fileCache, spans);
            return JavacExtractor.diagnose(model, draft.overrides(), draft.deletedFiles());
        } catch (IOException e) {
            return List.of("I/O error during fix verification: " + e.getMessage());
        }
    }

    private static void writeDraftToDisk(DraftResult draft) {
        Map<Path, SourceFile> byAbs = new TreeMap<>();
        for (SourceFile sf : draft.touchedOriginals().values()) {
            byAbs.put(sf.absPath(), sf);
        }
        try {
            for (Map.Entry<Path, String> e : draft.overrides().entrySet()) {
                SourceFile orig = byAbs.get(e.getKey());
                String out = orig != null ? orig.restoreFormatting(e.getValue()) : e.getValue();
                Files.writeString(e.getKey(), out, StandardCharsets.UTF_8);
            }
            for (Path del : draft.deletedFiles()) {
                Files.deleteIfExists(del);
            }
        } catch (IOException e) {
            // Best-effort rollback of originals
            for (SourceFile orig : draft.touchedOriginals().values()) {
                try {
                    Files.writeString(orig.absPath(), orig.restoreFormatting(orig.lfText()), StandardCharsets.UTF_8);
                } catch (IOException ignored) {
                }
            }
            throw new ToolError("failed writing fixes to disk (rolled back): " + e.getMessage(), e);
        }
    }

    private static SourceFile loadCached(Path projectRoot, Map<String, SourceFile> cache, String rel) throws IOException {
        SourceFile sf = cache.get(rel);
        if (sf == null) {
            sf = SourceFile.read(projectRoot, rel);
            cache.put(rel, sf);
        }
        return sf;
    }

    private static void requireCleanTree(Path projectRoot) {
        try {
            Process p = new ProcessBuilder("git", "-C", projectRoot.toString(),
                    "status", "--porcelain", "--untracked-files=no", "--", ".")
                    .redirectErrorStream(true)
                    .start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = p.waitFor();
            if (code != 0) {
                throw new ToolError("`jakiri fix` refuses to edit files outside a clean git work tree "
                        + "(pass `--allow-dirty` to override)");
            }
            if (!out.isBlank()) {
                throw new ToolError("`jakiri fix` refuses to edit a dirty git work tree; "
                        + "commit or stash tracked changes first, or pass `--allow-dirty`");
            }
            Process ign = new ProcessBuilder("git", "-C", projectRoot.toString(), "check-ignore", "-q", ".")
                    .redirectErrorStream(true)
                    .start();
            if (ign.waitFor() == 0) {
                throw new ToolError("`jakiri fix` refuses to edit a git-ignored directory (pass `--allow-dirty` to override)");
            }
        } catch (ToolError e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolError("interrupted while checking git status", e);
        } catch (IOException e) {
            throw new ToolError("`jakiri fix` could not verify git work tree: " + e.getMessage()
                    + " (pass `--allow-dirty` to override)", e);
        }
    }
}

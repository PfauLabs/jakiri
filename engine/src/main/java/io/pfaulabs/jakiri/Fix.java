package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.LibraryModels;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.FixEdits.DraftResult;
import io.pfaulabs.jakiri.FixEdits.SourceFile;
import io.pfaulabs.jakiri.FixEdits.Span;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.JavacExtractor;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/**
 * Mechanical autofixer ({@code jakiri fix}) matching the OneMoreLint safety contract:
 * clean git worktree required (unless {@code --allow-dirty}), deterministic rule priority,
 * overlap/containment handling, in-memory javac verification with recursive bisection,
 * and {@code --dry-run} support without modifying disk.
 */
@UtilityClass
final class Fix {
    private static final List<String> FIX_ORDER = List.of(
            "unwired-code",
            "write-only-state",
            "overwide-contract",
            "overwide-visibility"
    );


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

    private record RejectedCandidate(Candidate candidate, String error) {}

    static FixSummary run(
            Path projectRoot,
            BuildModel model,
            Configuration config,
            Set<String> selectedRules,
            Set<String> baselineFingerprints,
            boolean dryRun,
            boolean allowDirty
    ) {
        if (!allowDirty) {
            requireCleanTree(projectRoot);
        }

        var models = LibraryModels.resolve(projectRoot, config);
        var session = JavacExtractor.openSession(model, models.semanticModels());
        var initial = Analyzer.analyzeFacts(
                session.initialFacts(), models, config, selectedRules, baselineFingerprints
        );

        var fileCharsets = buildFileCharsets(model, initial.program());
        var fileCache = new TreeMap<String, SourceFile>();
        var planned = new ArrayList<Candidate>();
        var unmatched = new ArrayList<String>();
        planCandidates(projectRoot, initial.program(), initial.report(), fileCharsets, fileCache, planned, unmatched);

        var chosen = resolveConflicts(planned, unmatched);
        var rejected = new ArrayList<RejectedCandidate>();
        var kept = new ArrayList<Candidate>();
        if (!chosen.isEmpty()) {
            bisectKeep(projectRoot, session, fileCache, chosen, List.of(), null, kept, rejected);
            if (!kept.isEmpty() && !rejected.isEmpty()) {
                var retryBatch = rejected.stream().map(RejectedCandidate::candidate).toList();
                var retryKept = new ArrayList<Candidate>();
                var retryRejected = new ArrayList<RejectedCandidate>();
                bisectKeep(projectRoot, session, fileCache, retryBatch, kept, null, retryKept, retryRejected);
                kept.addAll(retryKept);
                rejected = retryRejected;
            }
        }
        var broken = rejected.stream()
                .map(r -> new BrokenCandidate(r.candidate().label(), r.error()))
                .toList();
        if (kept.isEmpty()) {
            return new FixSummary(dryRun, 0, 0, 0, Map.of(), broken, unmatched, initial.report());
        }

        var finalDraft = applyKeptEdits(projectRoot, fileCache, kept);
        if (!dryRun) {
            writeDraftToDisk(finalDraft);
        }

        // Re-analyze final state via incremental session (overrides + deletedFiles match disk after writing)
        var after = Analyzer.analyzeFacts(
                session.reextract(finalDraft.overrides(), finalDraft.deletedFiles()),
                models, config, selectedRules, baselineFingerprints
        );
        return buildSummary(dryRun, kept, finalDraft, broken, unmatched, after.report());
    }

    private static List<Candidate> resolveConflicts(List<Candidate> planned, List<String> unmatched) {
        // Drop candidates contained inside an earlier deletion; move partial overlaps to unmatched.
        var chosen = new ArrayList<Candidate>();
        var takenByFile = new HashMap<String, List<Span>>();
        for (var c : planned) {
            var status = checkConflict(c.spans(), takenByFile);
            if (status == 0) {
                chosen.add(c);
                for (var sp : c.spans()) {
                    takenByFile.computeIfAbsent(sp.relPath(), k -> new ArrayList<>()).add(sp);
                }
            } else if (status == 2) {
                unmatched.add(c.label());
            }
        }
        return chosen;
    }

    private static DraftResult applyKeptEdits(
            Path projectRoot,
            Map<String, SourceFile> fileCache,
            List<Candidate> kept
    ) {
        try {
            var keptSpans = kept.stream().flatMap(c -> c.spans().stream()).toList();
            return FixEdits.applyEdits(projectRoot, fileCache, keptSpans);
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
            Finding.Report leftReport
    ) {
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
        var touchedFiles = finalDraft.overrides().size() + finalDraft.deletedFiles().size();
        return new FixSummary(dryRun, fixedCount, removedSup, touchedFiles, fixedByRule, broken, unmatched, leftReport);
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
            appendRuleCounts(sb, summary.fixedByRule());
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
            appendRuleCounts(sb, leftByRule);
        }
        return sb.toString();
    }

    private static void appendRuleCounts(StringBuilder sb, Map<String, Integer> counts) {
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> sb.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n'));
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

    private static Charset parseCharset(String encoding) {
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
            Path projectRoot,
            Program program,
            Finding.Report report,
            Map<String, Charset> fileCharsets,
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
                List<Span> spans = buildSpansForFinding(projectRoot, program, fileCharsets, fileCache, f);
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
            if (u == null || u.isAnnotation() || n.pos() == null) {
                continue;
            }
            Pos pos = n.pos();
            String label = pos.file() + ":" + pos.line() + ":" + pos.column() + ": unused suppression";
            try {
                SourceFile sf = FixEdits.loadCached(
                        projectRoot, fileCache, pos.file(),
                        fileCharsets.getOrDefault(pos.file(), StandardCharsets.UTF_8)
                );
                Span sp = FixEdits.deleteCommentDirective(pos.file(), sf.lfText(), pos);
                planned.add(new Candidate("unused-suppression", label, true, List.of(sp)));
            } catch (IOException e) {
                unmatched.add(label);
            }
        }
    }

    private static List<Span> buildSpansForFinding(
            Path projectRoot,
            Program program,
            Map<String, Charset> fileCharsets,
            Map<String, SourceFile> fileCache,
            Finding.Item f
    ) throws IOException {
        return switch (f.autofix()) {
            case Finding.DeleteDecl del -> {
                DeclEntry de = program.declsByKey.get(del.declKey());
                if (de == null) yield List.of();
                String rel = de.decl().declPos().file();
                SourceFile sf = FixEdits.loadCached(
                        projectRoot, fileCache, rel, fileCharsets.getOrDefault(rel, StandardCharsets.UTF_8)
                );
                yield List.of(FixEdits.expandDeclarationDelete(rel, sf.lfText(), de.decl().declPos(), true));
            }
            case Finding.DeleteWriteOnly dwo -> {
                DeclEntry de = program.declsByKey.get(dwo.fieldKey());
                if (de == null) yield List.of();
                List<Span> spans = new ArrayList<>();
                String fieldFile = de.decl().declPos().file();
                SourceFile fieldSf = FixEdits.loadCached(
                        projectRoot, fileCache, fieldFile, fileCharsets.getOrDefault(fieldFile, StandardCharsets.UTF_8)
                );
                spans.add(FixEdits.expandDeclarationDelete(fieldFile, fieldSf.lfText(), de.decl().declPos(), true));
                for (Pos wp : dwo.writeStatementPositions()) {
                    SourceFile wsf = FixEdits.loadCached(
                            projectRoot, fileCache, wp.file(),
                            fileCharsets.getOrDefault(wp.file(), StandardCharsets.UTF_8)
                    );
                    spans.add(FixEdits.expandDeclarationDelete(wp.file(), wsf.lfText(), wp, false));
                }
                yield spans;
            }
            case Finding.StripNullable sn -> {
                Pos p = sn.nullableAnnotationPos();
                SourceFile sf = FixEdits.loadCached(
                        projectRoot, fileCache, p.file(), fileCharsets.getOrDefault(p.file(), StandardCharsets.UTF_8)
                );
                yield List.of(FixEdits.stripAnnotation(p.file(), sf.lfText(), p));
            }
            case Finding.NarrowVisibility nv -> {
                Pos p = nv.declPos();
                SourceFile sf = FixEdits.loadCached(
                        projectRoot, fileCache, p.file(), fileCharsets.getOrDefault(p.file(), StandardCharsets.UTF_8)
                );
                Span sp = FixEdits.narrowVisibility(p.file(), sf.lfText(), p, nv.targetVisibility());
                yield sp != null ? List.of(sp) : List.of();
            }
            case null -> List.of();
        };
    }

    /**
     * @return 0 = compatible, 1 = completely contained inside an earlier deletion, 2 = partial overlap conflict
     */
    private static int checkConflict(List<Span> candidateSpans, Map<String, List<Span>> takenByFile) {
        boolean allContained = true;
        for (Span s : candidateSpans) {
            List<Span> fileTaken = takenByFile.get(s.relPath());
            if (fileTaken == null) {
                allContained = false;
                continue;
            }
            boolean containedInSome = false;
            for (Span t : fileTaken) {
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
            JavacExtractor.Session session,
            Map<String, SourceFile> fileCache,
            List<Candidate> batch,
            List<Candidate> committed,
            List<String> knownFailure,
            List<Candidate> keptOut,
            List<RejectedCandidate> rejectedOut
    ) {
        List<String> errors;
        if (knownFailure != null) {
            errors = knownFailure;
        } else {
            List<Candidate> trial = new ArrayList<>(committed.size() + batch.size());
            trial.addAll(committed);
            trial.addAll(batch);
            errors = verifyCandidates(projectRoot, session, fileCache, trial);
        }
        if (errors.isEmpty()) {
            keptOut.addAll(batch);
            return;
        }
        if (batch.size() == 1) {
            rejectedOut.add(new RejectedCandidate(batch.get(0), errors.get(0)));
            return;
        }
        int mid = batch.size() / 2;
        List<Candidate> left = batch.subList(0, mid);
        List<Candidate> right = batch.subList(mid, batch.size());

        List<Candidate> keptLeft = new ArrayList<>();
        bisectKeep(projectRoot, session, fileCache, left, committed, null, keptLeft, rejectedOut);
        keptOut.addAll(keptLeft);

        List<Candidate> withLeft = new ArrayList<>(committed.size() + keptLeft.size());
        withLeft.addAll(committed);
        withLeft.addAll(keptLeft);
        List<String> rightKnownFailure = keptLeft.size() == left.size() ? errors : null;
        bisectKeep(projectRoot, session, fileCache, right, withLeft, rightKnownFailure, keptOut, rejectedOut);
    }

    private static List<String> verifyCandidates(
            Path projectRoot,
            JavacExtractor.Session session,
            Map<String, SourceFile> fileCache,
            List<Candidate> candidates
    ) {
        try {
            List<Span> spans = candidates.stream().flatMap(c -> c.spans().stream()).toList();
            DraftResult draft = FixEdits.applyEdits(projectRoot, fileCache, spans);
            return session.diagnose(draft.overrides(), draft.deletedFiles());
        } catch (IOException e) {
            return List.of("I/O error during fix verification: " + e.getMessage());
        }
    }

    private static void writeDraftToDisk(DraftResult draft) {
        try {
            for (Map.Entry<Path, String> e : draft.overrides().entrySet()) {
                SourceFile orig = draft.touchedOriginals().get(e.getKey());
                Charset cs = orig != null ? orig.charset() : StandardCharsets.UTF_8;
                String out = orig != null ? orig.restoreFormatting(e.getValue()) : e.getValue();
                Files.writeString(e.getKey(), out, cs);
            }
            for (Path del : draft.deletedFiles()) {
                Files.deleteIfExists(del);
            }
        } catch (IOException e) {
            // Best-effort rollback of originals
            for (SourceFile orig : draft.touchedOriginals().values()) {
                try {
                    Files.writeString(orig.absPath(), orig.restoreFormatting(orig.lfText()), orig.charset());
                } catch (IOException ignored) {
                }
            }
            throw new ToolError("failed writing fixes to disk (rolled back): " + e.getMessage(), e);
        }
    }

    private static void requireCleanTree(Path projectRoot) {
        var git = resolveGitExecutable(System.getenv(), System.getProperty("os.name", ""));
        try {
            Process p = new ProcessBuilder(git, "-C", projectRoot.toString(),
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
            Process ign = new ProcessBuilder(git, "-C", projectRoot.toString(), "check-ignore", "-q", ".")
                    .redirectErrorStream(true)
                    .start();
            if (ign.waitFor() == 0) {
                throw new ToolError("`jakiri fix` refuses to edit a git-ignored directory (pass `--allow-dirty` to override)");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolError("interrupted while checking git status", e);
        } catch (IOException e) {
            throw new ToolError("`jakiri fix` requires `git` to verify a clean work tree, but could not run `"
                    + git + "`: " + e.getMessage()
                    + " (ensure git is on PATH, set `JAKIRI_GIT`, or pass `--allow-dirty` to skip the clean-tree check)", e);
        }
    }

    static String resolveGitExecutable(Map<String, String> env, String osName) {
        var explicit = envLookupIgnoreCase(env, "JAKIRI_GIT");
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }
        var isWindows = osName != null && osName.toLowerCase(Locale.ROOT).contains("win");
        if (!isWindows) {
            return "git";
        }
        var pathEnv = envLookupIgnoreCase(env, "PATH");
        if (pathEnv != null && !pathEnv.isBlank()) {
            for (var rawEntry : pathEnv.split(";")) {
                var entry = stripSurroundingQuotes(rawEntry.trim());
                if (entry.isEmpty()) {
                    continue;
                }
                for (var candidate : List.of("git.exe", "git.cmd", "git.bat")) {
                    var found = probeExecutable(entry, candidate);
                    if (found != null) {
                        return found;
                    }
                }
            }
        }
        for (var fallback : windowsGitFallbackPaths(env)) {
            var found = probeRegularFile(fallback);
            if (found != null) {
                return found;
            }
        }
        return "git";
    }

    private static List<String> windowsGitFallbackPaths(Map<String, String> env) {
        var paths = new ArrayList<String>();
        paths.add("C:\\Program Files\\Git\\cmd\\git.exe");
        paths.add("C:\\Program Files\\Git\\bin\\git.exe");
        paths.add("C:\\Program Files (x86)\\Git\\cmd\\git.exe");
        var localAppData = envLookupIgnoreCase(env, "LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            paths.add(localAppData.trim() + "\\Programs\\Git\\cmd\\git.exe");
        }
        var userProfile = envLookupIgnoreCase(env, "USERPROFILE");
        if (userProfile != null && !userProfile.isBlank()) {
            paths.add(userProfile.trim() + "\\scoop\\shims\\git.exe");
        }
        return paths;
    }

    private static String envLookupIgnoreCase(Map<String, String> env, String targetKey) {
        if (env == null) {
            return null;
        }
        var direct = env.get(targetKey);
        if (direct != null) {
            return direct;
        }
        for (var e : env.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(targetKey)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String stripSurroundingQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1).trim();
        }
        return value;
    }

    private static String probeExecutable(String dir, String name) {
        try {
            var p = Path.of(dir, name);
            return Files.isRegularFile(p) ? p.toString() : null;
        } catch (InvalidPathException ignored) {
            return null;
        }
    }

    private static String probeRegularFile(String rawPath) {
        try {
            var p = Path.of(rawPath);
            return Files.isRegularFile(p) ? p.toString() : null;
        } catch (InvalidPathException ignored) {
            return null;
        }
    }
}

package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DirectiveKind;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;

/**
 * Applies inline comment suppressions ({@code // jakiri-ignore[rule]: reason}), file-level
 * suppressions ({@code // jakiri-ignore-file[rule]: reason}), and
 * {@code @SuppressWarnings("jakiri:<rule>")} annotations with mandatory reasons.
 */
@UtilityClass
final class Suppressions {
    private static final String ANNOTATION_PREFIX = "jakiri:";

    record Result(List<Finding.Item> active, List<Finding.Note> notes, int suppressedCount) {}

    private sealed interface Scope permits FileWide, LineRange, AnnotationSpan {}

    private record FileWide(String dir) implements Scope {}

    private record LineRange(int startLine, int endLine) implements Scope {}

    private record AnnotationSpan(
            int startOffset,
            int endOffset,
            int startLine,
            int endLine,
            boolean onTopLevelType
    ) implements Scope {}

    @RequiredArgsConstructor
    private static final class Entry {
        final String file;
        final Scope scope;
        final Pos pos;
        final List<String> rules;
        final String label;
        boolean used;

        boolean isFileWide() {
            return scope instanceof FileWide;
        }

        boolean isAnnotation() {
            return scope instanceof AnnotationSpan;
        }

        boolean matches(Finding.Item f) {
            if (!rules.contains(f.rule().name()) || f.pos() == null) {
                return false;
            }
            if (f.rule().name().equals(Rules.WIDE_DIRECTORY)) {
                return scope instanceof FileWide fw && fw.dir().equals(f.key());
            }
            if (!file.equals(f.pos().file())) {
                return false;
            }
            return switch (scope) {
                case FileWide ignored -> true;
                case LineRange lr -> f.pos().line() >= lr.startLine() && f.pos().line() <= lr.endLine();
                case AnnotationSpan as -> {
                    var offset = f.pos().startOffset();
                    if (offset >= as.startOffset() && offset <= as.endOffset()) {
                        yield true;
                    }
                    yield offset == 0 && f.pos().endOffset() == 0
                            && (as.onTopLevelType()
                            || (f.pos().line() >= as.startLine() && f.pos().line() <= as.endLine()));
                }
            };
        }
    }

    static Result apply(
            Program program,
            Predicate<String> isPathExcluded,
            Set<String> selectedRules,
            List<Finding.Item> rawFindings
    ) {
        var notes = new ArrayList<Finding.Note>();
        var valid = collectValidEntries(program, isPathExcluded, notes);

        var byFile = new HashMap<String, List<Entry>>();
        var fileWideEntries = new ArrayList<Entry>();
        for (var e : valid) {
            byFile.computeIfAbsent(e.file, k -> new ArrayList<>()).add(e);
            if (e.isFileWide()) {
                fileWideEntries.add(e);
            }
        }

        var active = new ArrayList<Finding.Item>();
        var suppressed = 0;
        for (var f : rawFindings) {
            var candidates = f.rule().name().equals(Rules.WIDE_DIRECTORY)
                    ? fileWideEntries
                    : (f.pos() != null ? byFile.getOrDefault(f.pos().file(), List.of()) : List.<Entry>of());
            if (markFirstMatching(candidates, f)) {
                suppressed++;
            } else {
                active.add(f);
            }
        }

        reportUnusedEntries(valid, selectedRules, notes);
        return new Result(active, deduplicateAndSortNotes(notes), suppressed);
    }

    private static List<Entry> collectValidEntries(
            Program program,
            Predicate<String> isPathExcluded,
            List<Finding.Note> notes
    ) {
        var topLevelStartsByFile = new HashMap<String, Set<Integer>>();
        for (var de : program.declsByKey.values()) {
            var d = de.decl();
            if (d.ownerKey() == null && Program.isTypeDecl(d.kind()) && d.declPos() != null) {
                topLevelStartsByFile.computeIfAbsent(d.declPos().file(), k -> new HashSet<>())
                        .add(d.declPos().startOffset());
            }
        }

        var valid = new ArrayList<Entry>();
        for (var fe : program.filesByPath.values()) {
            var path = fe.file().path();
            if (fe.file().isGenerated() || isPathExcluded.test(path)) {
                continue;
            }
            var dir = parentDir(path);
            for (var d : fe.file().directives()) {
                if (d.malformed()) {
                    var note = d.malformedNote() != null
                            ? d.malformedNote()
                            : "malformed jakiri-ignore directive";
                    notes.add(new Finding.Note(note, d.pos()));
                    continue;
                }
                var tag = d.kind() == DirectiveKind.FILE ? "jakiri-ignore-file" : "jakiri-ignore";
                var label = tag + "[" + String.join(", ", d.rules()) + "]";
                if (noteIfUnknownRule(d.rules(), label, d.pos(), notes)) {
                    continue;
                }
                Scope scope = d.kind() == DirectiveKind.FILE
                        ? new FileWide(dir)
                        : new LineRange(d.coversStartLine(), d.coversEndLine());
                valid.add(new Entry(path, scope, d.pos(), d.rules(), label));
            }
            var topLevelStarts = topLevelStartsByFile.getOrDefault(path, Set.of());
            for (var sa : fe.file().suppressAnnotations()) {
                var jakiriRules = sa.values().stream()
                        .filter(v -> v.startsWith(ANNOTATION_PREFIX))
                        .map(v -> v.substring(ANNOTATION_PREFIX.length()).trim())
                        .toList();
                if (jakiriRules.isEmpty()) {
                    continue;
                }
                var label = "@SuppressWarnings(\"jakiri:" + String.join("\", \"jakiri:", jakiriRules) + "\")";
                if (noteIfUnknownRule(jakiriRules, label, sa.pos(), notes)) {
                    continue;
                }
                if (sa.adjacentReason() == null || sa.adjacentReason().isBlank()) {
                    notes.add(new Finding.Note(
                            label + " has no reason comment and is ignored; add a `// <why>` comment above or beside it",
                            sa.pos()
                    ));
                    continue;
                }
                var covers = sa.coversPos();
                var onTopLevel = covers.line() == 1 || topLevelStarts.contains(covers.startOffset());
                var scope = new AnnotationSpan(
                        covers.startOffset(), covers.endOffset(), covers.line(), covers.endLine(), onTopLevel
                );
                valid.add(new Entry(path, scope, sa.pos(), jakiriRules, label));
            }
        }
        return valid;
    }

    private static String parentDir(String path) {
        var slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(0, slash) : ".";
    }

    private static boolean markFirstMatching(List<Entry> candidates, Finding.Item f) {
        for (var e : candidates) {
            if (e.matches(f)) {
                e.used = true;
                return true;
            }
        }
        return false;
    }

    private static void reportUnusedEntries(
            List<Entry> valid,
            Set<String> selectedRules,
            List<Finding.Note> notes
    ) {
        for (var e : valid) {
            if (e.used) {
                continue;
            }
            if (!e.rules.isEmpty() && e.rules.stream().allMatch(selectedRules::contains)) {
                notes.add(new Finding.Note(
                        "unused " + e.label + ": nothing here is reported any more; remove it",
                        e.pos, new Finding.UnusedSuppression(e.isAnnotation())
                ));
            }
        }
    }

    private static List<Finding.Note> deduplicateAndSortNotes(List<Finding.Note> notes) {
        var seenNotes = new HashSet<String>();
        var uniqueNotes = new ArrayList<Finding.Note>();
        for (var n : notes) {
            var key = (n.pos() == null ? "" : n.pos().location()) + "|" + n.message();
            if (seenNotes.add(key)) {
                uniqueNotes.add(n);
            }
        }
        uniqueNotes.sort(Comparator
                .comparing(Finding.Note::pos, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Finding.Note::message));
        return uniqueNotes;
    }

    private static boolean noteIfUnknownRule(List<String> rules, String label, Pos pos, List<Finding.Note> notes) {
        for (var r : rules) {
            if (!Rules.BY_NAME.containsKey(r)) {
                notes.add(new Finding.Note(label + " names unknown rule `" + r + "` and is ignored", pos));
                return true;
            }
        }
        return false;
    }
}

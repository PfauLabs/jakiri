package io.github.onemorelint.jakiri;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.DirectiveKind;
import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;

/**
 * Applies inline comment suppressions ({@code // jakiri-ignore[rule]: reason}), file-level
 * suppressions ({@code // jakiri-ignore-file[rule]: reason}), and
 * {@code @SuppressWarnings("jakiri:<rule>")} annotations with mandatory reasons.
 */
@UtilityClass
public final class Suppressions {
    private static final String ANNOTATION_PREFIX = "jakiri:";

    public record Result(List<Finding.Item> active, List<Finding.Note> notes, int suppressedCount) {}

    @RequiredArgsConstructor
    private static final class Entry {
        final String file;
        final String dir;
        final boolean fileWide;
        final boolean isAnnotation;
        final Pos pos;
        final int rangeStart;
        final int rangeEnd;
        final List<String> rules;
        final String label;
        boolean used;

        static Entry of(
                String file, boolean fileWide, boolean isAnnotation, Pos pos,
                int rangeStart, int rangeEnd, List<String> rules, String label
        ) {
            var slash = file.lastIndexOf('/');
            var dir = slash >= 0 ? file.substring(0, slash) : ".";
            return new Entry(file, dir, fileWide, isAnnotation, pos, rangeStart, rangeEnd, rules, label);
        }

        boolean matches(Finding.Item f) {
            if (!rules.contains(f.rule().name()) || f.pos() == null) return false;
            if (f.rule().name().equals("wide-directory") && fileWide) return dir.equals(f.key());
            if (!file.equals(f.pos().file())) return false;
            if (fileWide) return true;
            int value = isAnnotation ? f.pos().startOffset() : f.pos().line();
            return value >= rangeStart && value <= rangeEnd;
        }
    }

    public static Result apply(
            Program program,
            Predicate<String> isPathExcluded,
            Set<String> selectedRules,
            List<Finding.Item> rawFindings
    ) {
        var notes = new ArrayList<Finding.Note>();
        var valid = new ArrayList<Entry>();

        for (var fe : program.filesByPath.values()) {
            var path = fe.file().path();
            if (fe.file().isGenerated() || isPathExcluded.test(path)) continue;

            for (var d : fe.file().directives()) {
                if (d.malformed()) {
                    notes.add(new Finding.Note(d.malformedNote(), d.pos()));
                    continue;
                }
                var tag = d.kind() == DirectiveKind.FILE ? "jakiri-ignore-file" : "jakiri-ignore";
                var label = tag + "[" + String.join(", ", d.rules()) + "]";
                if (noteIfUnknownRule(d.rules(), label, d.pos(), notes)) continue;
                valid.add(Entry.of(
                        path, d.kind() == DirectiveKind.FILE, false, d.pos(),
                        d.coversStartLine(), d.coversEndLine(), d.rules(), label
                ));
            }

            for (var sa : fe.file().suppressAnnotations()) {
                var jakiriRules = sa.values().stream()
                        .filter(v -> v.startsWith(ANNOTATION_PREFIX))
                        .map(v -> v.substring(ANNOTATION_PREFIX.length()).trim())
                        .toList();
                if (jakiriRules.isEmpty()) continue;

                var label = "@SuppressWarnings(\"jakiri:" + String.join("\", \"jakiri:", jakiriRules) + "\")";
                if (noteIfUnknownRule(jakiriRules, label, sa.pos(), notes)) continue;
                if (sa.adjacentReason() == null || sa.adjacentReason().isBlank()) {
                    notes.add(new Finding.Note(
                            label + " has no reason comment and is ignored; add a `// <why>` comment above or beside it",
                            sa.pos()
                    ));
                    continue;
                }
                valid.add(Entry.of(
                        path, false, true, sa.pos(),
                        sa.coversPos().startOffset(), sa.coversPos().endOffset(),
                        jakiriRules, label
                ));
            }
        }

        var byFile = new TreeMap<String, List<Entry>>();
        var fileWideEntries = new ArrayList<Entry>();
        for (var e : valid) {
            byFile.computeIfAbsent(e.file, k -> new ArrayList<>()).add(e);
            if (e.fileWide) fileWideEntries.add(e);
        }

        var active = new ArrayList<Finding.Item>();
        var suppressed = 0;
        for (var f : rawFindings) {
            var candidates = f.rule().name().equals("wide-directory")
                    ? fileWideEntries
                    : (f.pos() != null ? byFile.getOrDefault(f.pos().file(), List.of()) : List.<Entry>of());
            var matched = false;
            for (var e : candidates) {
                if (e.matches(f)) {
                    e.used = true;
                    matched = true;
                    break;
                }
            }
            if (matched) suppressed++;
            else active.add(f);
        }

        for (var e : valid) {
            if (e.used) continue;
            var anyRan = e.rules.stream().anyMatch(selectedRules::contains);
            var allRan = e.rules.stream().allMatch(selectedRules::contains);
            if (anyRan) {
                var removable = allRan ? new Finding.UnusedSuppression(e.isAnnotation) : null;
                notes.add(new Finding.Note(
                        "unused " + e.label + ": nothing here is reported any more; remove it",
                        e.pos, removable
                ));
            }
        }

        var seenNotes = new TreeSet<String>();
        var uniqueNotes = new ArrayList<Finding.Note>();
        for (var n : notes) {
            var key = (n.pos() == null ? "" : n.pos().file() + ":" + n.pos().line() + ":" + n.pos().column())
                    + "|" + n.message();
            if (seenNotes.add(key)) uniqueNotes.add(n);
        }
        uniqueNotes.sort(Comparator
                .comparing(Finding.Note::pos, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Finding.Note::message));

        return new Result(active, uniqueNotes, suppressed);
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

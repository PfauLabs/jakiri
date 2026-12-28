package io.pfaulabs.jakiri.core;

import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.List;
import java.util.Set;
import lombok.Builder;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Diagnostics, notes, and mechanical autofix descriptors emitted by rules and suppressions.
@UtilityClass
public final class Finding {

    public sealed interface Autofix
            permits DeleteDecl, DeleteWriteOnly, StripNullable, NarrowVisibility, Rewrite, WrapInTry {}

    public record DeleteDecl(String declKey) implements Autofix {}

    public record DeleteWriteOnly(String fieldKey, List<Pos> writeStatementPositions) implements Autofix {
        public DeleteWriteOnly {
            writeStatementPositions = List.copyOf(writeStatementPositions);
        }
    }

    public record StripNullable(Pos nullableAnnotationPos) implements Autofix {}

    public record NarrowVisibility(Pos declPos, Visibility targetVisibility) implements Autofix {}

    /// Replaces each match of a regular expression at a place, where `$1` stands for its first group, and imports the
    /// type that the new text needs, if any.
    public record Rewrite(
            Pos at,
            String find,
            String replacement,
            @Nullable String newImport) implements Autofix {
        /// Puts an annotation on a line of its own above a declaration.
        public static Rewrite annotate(Pos declaration, String annotation, String newImport) {
            return new Rewrite(declaration, "\\A", annotation + "\n" + " ".repeat(declaration.column() - 1), newImport);
        }

        /// A change that needs no import.
        public static Rewrite of(Pos at, String find, String replacement) {
            return new Rewrite(at, find, replacement, null);
        }
    }

    /// Moves what opens a resource, and all that comes after it in the block, into a `try (...)` statement.
    public record WrapInTry(Pos opened) implements Autofix {}

    public record UnusedSuppression(boolean isAnnotation) {}

    @Builder
    public record Item(
            Rules.Rule rule,
            String key,
            String message,
            Pos pos,
            List<String> evidence,
            String fix,
            String legitIf,
            @Nullable Autofix autofix) {
        // Lombok @Builder passes null for unset record components
        @SuppressWarnings({"ConstantValue", "RedundantNullCheck"})
        public Item {
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }

        public String fingerprint() {
            return Rules.fingerprint(rule.name(), key);
        }

        public boolean fixable() {
            return autofix != null;
        }
    }

    public record Note(
            String message, @Nullable Pos pos, @Nullable UnusedSuppression unusedSuppression) {
        public Note(String message, @Nullable Pos pos) {
            this(message, pos, null);
        }
    }

    /// @param preexisting how many findings `--since` hides
    /// @param since the revision of `--since`
    public record Report(
            List<Item> findings,
            List<Note> notes,
            int suppressed,
            int baselined,
            int preexisting,
            @Nullable String since) {
        public Report {
            findings = List.copyOf(findings);
            notes = List.copyOf(notes);
        }

        /// Hides the findings that were there at `revision`.
        public Report since(String revision, Set<String> knownFingerprints) {
            var fresh = findings.stream()
                    .filter(f -> !knownFingerprints.contains(f.fingerprint()))
                    .toList();
            return new Report(fresh, notes, suppressed, baselined, findings.size() - fresh.size(), revision);
        }

        public boolean hasFailureFindings() {
            for (var item : findings) {
                if (item.rule().severity() != Rules.Severity.INFO) {
                    return true;
                }
            }
            return false;
        }
    }
}

package io.github.onemorelint.jakiri.core;

import io.github.onemorelint.jakiri.semantic.Facts.Pos;
import java.util.List;

/**
 * Diagnostics, notes, and mechanical autofix descriptors emitted by rules and suppressions.
 */
public final class Finding {
    private Finding() {}

    public sealed interface Autofix permits DeleteDecls, DeleteWriteOnly, StripNullable, NarrowVisibility {}

    public record DeleteDecls(List<String> declKeys) implements Autofix {
        public DeleteDecls {
            declKeys = List.copyOf(declKeys);
        }
    }

    public record DeleteWriteOnly(String fieldKey, List<Pos> writeStatementPositions) implements Autofix {
        public DeleteWriteOnly {
            writeStatementPositions = List.copyOf(writeStatementPositions);
        }
    }

    public record StripNullable(Pos nullableAnnotationPos) implements Autofix {}

    public record NarrowVisibility(Pos declPos, String targetVisibility) implements Autofix {}

    public record UnusedSuppression(
            Pos pos,
            boolean isAnnotation,
            List<String> ruleNames
    ) {
        public UnusedSuppression {
            ruleNames = List.copyOf(ruleNames);
        }
    }

    public record Item(
            Rules.Rule rule,
            String key,
            String message,
            Pos pos,
            List<String> evidence,
            String fix,
            String legitIf,
            Autofix autofix
    ) {
        public Item {
            evidence = List.copyOf(evidence);
        }

        public String fingerprint() {
            return Rules.fingerprint(rule.name(), key);
        }

        public boolean fixable() {
            return autofix != null;
        }
    }

    public record Note(
            String message,
            Pos pos,
            UnusedSuppression unusedSuppression
    ) {
        public Note(String message, Pos pos) {
            this(message, pos, null);
        }
    }

    public record Report(
            List<Item> findings,
            List<Note> notes,
            int suppressed,
            int baselined
    ) {
        public Report {
            findings = List.copyOf(findings);
            notes = List.copyOf(notes);
        }
    }
}

package io.pfaulabs.jakiri.core;

import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.List;
import java.util.Objects;

/**
 * Diagnostics, notes, and mechanical autofix descriptors emitted by rules and suppressions.
 */
public final class Finding {
    private Finding() {}

    public sealed interface Autofix permits DeleteDecl, DeleteWriteOnly, StripNullable, NarrowVisibility {}

    public record DeleteDecl(String declKey) implements Autofix {}

    public record DeleteWriteOnly(String fieldKey, List<Pos> writeStatementPositions) implements Autofix {
        public DeleteWriteOnly {
            writeStatementPositions = List.copyOf(writeStatementPositions);
        }
    }

    public record StripNullable(Pos nullableAnnotationPos) implements Autofix {}

    public record NarrowVisibility(Pos declPos, String targetVisibility) implements Autofix {}

    public record UnusedSuppression(boolean isAnnotation) {}

    public static final class Item {
        private final Rules.Rule rule;
        private final String key;
        private final String message;
        private final Pos pos;
        private final List<String> evidence;
        private final String fix;
        private final String legitIf;
        private final Autofix autofix;
        private String cachedFingerprint;

        public Item(
                Rules.Rule rule,
                String key,
                String message,
                Pos pos,
                List<String> evidence,
                String fix,
                String legitIf,
                Autofix autofix
        ) {
            this.rule = rule;
            this.key = key;
            this.message = message;
            this.pos = pos;
            this.evidence = List.copyOf(evidence);
            this.fix = fix;
            this.legitIf = legitIf;
            this.autofix = autofix;
        }

        public Rules.Rule rule() {
            return rule;
        }

        public String key() {
            return key;
        }

        public String message() {
            return message;
        }

        public Pos pos() {
            return pos;
        }

        public List<String> evidence() {
            return evidence;
        }

        public String fix() {
            return fix;
        }

        public String legitIf() {
            return legitIf;
        }

        public Autofix autofix() {
            return autofix;
        }

        public String fingerprint() {
            String fp = cachedFingerprint;
            if (fp == null) {
                fp = Rules.fingerprint(rule.name(), key);
                cachedFingerprint = fp;
            }
            return fp;
        }

        public boolean fixable() {
            return autofix != null;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Item other)) return false;
            return Objects.equals(rule, other.rule)
                    && Objects.equals(key, other.key)
                    && Objects.equals(message, other.message)
                    && Objects.equals(pos, other.pos)
                    && Objects.equals(evidence, other.evidence)
                    && Objects.equals(fix, other.fix)
                    && Objects.equals(legitIf, other.legitIf)
                    && Objects.equals(autofix, other.autofix);
        }

        @Override
        public int hashCode() {
            return Objects.hash(rule, key, message, pos, evidence, fix, legitIf, autofix);
        }

        @Override
        public String toString() {
            return "Item[rule=" + rule + ", key=" + key + ", message=" + message + ", pos=" + pos
                    + ", evidence=" + evidence + ", fix=" + fix + ", legitIf=" + legitIf
                    + ", autofix=" + autofix + "]";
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

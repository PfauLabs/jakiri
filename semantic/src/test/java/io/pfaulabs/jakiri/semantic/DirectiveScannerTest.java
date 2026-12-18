package io.pfaulabs.jakiri.semantic;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.semantic.Facts.DirectiveKind;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

final class DirectiveScannerTest {
    @Nested
    class Suppressions {
        @Test
        void coversDeclarationBelowStackedMultiLineAnnotations() {
            var source = """
                    package demo;
                    class A {
                        // jakiri-ignore[unwired-code, pass-through]: reflective plugin hook
                        @Deprecated(
                            since = "1.0"
                        )
                        @SuppressWarnings("rawtypes")
                        void hook() {}
                    }
                    """;

            var scan = DirectiveScanner.scan("src/A.java", source);

            assertThat(scan.directives()).hasSize(1);
            var d = scan.directives().get(0);
            assertThat(d.malformed()).isFalse();
            assertThat(d.kind()).isEqualTo(DirectiveKind.LINE);
            assertThat(d.rules()).containsExactly("unwired-code", "pass-through");
            assertThat(d.coversStartLine()).isEqualTo(4);
            assertThat(d.coversEndLine()).isEqualTo(8);
        }

        @Test
        void parsesTrailingInlineAndFileWideDirectives() {
            var source = """
                    // jakiri-ignore-file[long-file]: state table
                    package demo;
                    class A {
                        int x; // jakiri-ignore[write-only-state]: read by debugger
                    }
                    """;

            var scan = DirectiveScanner.scan("src/A.java", source);

            assertThat(scan.directives()).hasSize(2);
            assertThat(scan.directives().get(0)).satisfies(d -> {
                assertThat(d.kind()).isEqualTo(DirectiveKind.FILE);
                assertThat(d.coversStartLine()).isEqualTo(1);
                assertThat(d.coversEndLine()).isEqualTo(Integer.MAX_VALUE);
            });
            assertThat(scan.directives().get(1)).satisfies(d -> {
                assertThat(d.kind()).isEqualTo(DirectiveKind.LINE);
                assertThat(d.coversStartLine()).isEqualTo(4);
                assertThat(d.coversEndLine()).isEqualTo(4);
            });
        }

        @Test
        void flagsMissingRuleAndMissingReasonAsMalformed() {
            var source = """
                    // jakiri-ignore: forgot brackets
                    // jakiri-ignore[unwired-code]
                    // jakiri-ignore[<rule>]: placeholder in doc comment
                    class A {}
                    """;

            var scan = DirectiveScanner.scan("src/A.java", source);

            assertThat(scan.directives()).hasSize(2);
            assertThat(scan.directives().get(0).malformed()).isTrue();
            assertThat(scan.directives().get(0).malformedNote()).contains("names no rule");
            assertThat(scan.directives().get(1).malformed()).isTrue();
            assertThat(scan.directives().get(1).malformedNote()).contains("has no reason");
        }

        @Test
        void ignoresDirectiveTextInsideStringLiterals() {
            var source = """
                    class A {
                        String s = "// jakiri-ignore[unwired-code]: not a comment";
                    }
                    """;

            var scan = DirectiveScanner.scan("src/A.java", source);

            assertThat(scan.directives()).isEmpty();
        }

        @Test
        void parsesMultiLineBlockCommentDirectiveAndStopsAtAnnotationInterface() {
            var source = """
                    package demo;
                    /* jakiri-ignore[unwired-code]: reflective annotation type
                     * additional context on second line
                     */
                    @Deprecated
                    @interface CustomAnno {
                        String value() default "";
                    }
                    """;

            var scan = DirectiveScanner.scan("src/CustomAnno.java", source);

            assertThat(scan.directives()).hasSize(1);
            var d = scan.directives().get(0);
            assertThat(d.malformed()).isFalse();
            assertThat(d.kind()).isEqualTo(DirectiveKind.LINE);
            assertThat(d.rules()).containsExactly("unwired-code");
            assertThat(d.coversStartLine()).isEqualTo(5);
            assertThat(d.coversEndLine()).isEqualTo(6);
        }
    }

    @Nested
    class CodeLinesAndMetadata {
        @Test
        void countsOnlyNonBlankNonCommentCodeLinesIncludingTextBlocks() {
            var source = """
                    // single line comment
                    /*
                     * block comment
                     */
                    package demo;

                    class A {
                        String sql = \"\"\"
                                SELECT 1
                                FROM dual
                                \"\"\";
                    }
                    """;

            var scan = DirectiveScanner.scan("src/A.java", source);

            assertThat(scan.codeLines()).isEqualTo(7);
            assertThat(scan.isGenerated()).isFalse();
        }

        @Test
        void detectsGeneratedByPathOrHeader() {
            assertThat(DirectiveScanner.scan("build/generated/Foo.java", "class Foo {}")
                            .isGenerated())
                    .isTrue();
            assertThat(DirectiveScanner.scan("src/Foo.java", "// Auto-generated by protoc\nclass Foo {}")
                            .isGenerated())
                    .isTrue();
            assertThat(DirectiveScanner.scan("src/Foo.java", "class Foo {}").isGenerated())
                    .isFalse();
        }

        @Test
        void findsAdjacentReasonCommentAboveOrTrailing() {
            var lines = java.util.List.of(
                    "// accessed reflectively by JMX",
                    "@SuppressWarnings(\"jakiri:unwired-code\")",
                    "void m() {}",
                    "@SuppressWarnings(\"jakiri:unwired-code\") // trailing reason",
                    "@SuppressWarnings(\"http://not-a-comment\") /* block // ignored */ // actual reason");

            assertThat(DirectiveScanner.findAdjacentReason(lines, 2)).isEqualTo("accessed reflectively by JMX");
            assertThat(DirectiveScanner.findAdjacentReason(lines, 4)).isEqualTo("trailing reason");
            assertThat(DirectiveScanner.findAdjacentReason(lines, 5)).isEqualTo("actual reason");
            assertThat(DirectiveScanner.findAdjacentReason(lines, 3)).isNull();
        }

        @Test
        void lexesTextBlockWithTrailingQuoteBeforeClosingDelimiter() {
            var text = "\"\"\"\nhello\"\"\"\" + 1";
            assertThat(JavaLex.skipQuotedLiteral(text, 0, text.length())).isEqualTo(text.indexOf(" + 1"));
        }
    }
}

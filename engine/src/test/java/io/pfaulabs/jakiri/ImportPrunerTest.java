package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

final class ImportPrunerTest {
    private static final String IMPORT = "import java.util.List;";

    @Test
    void keepsAnImportThatAMarkdownCommentLinksTo() {
        var before = """
                package demo;

                import java.util.List;

                /// Holds a [List].
                class Main {
                    List<String> names;
                }
                """;
        var after = before.replace("    List<String> names;\n", "");

        assertThat(ImportPruner.pruneNewlyUnusedImports(before, after)).contains(IMPORT);
        assertThat(ImportPruner.pruneNewlyUnusedImports(before, after.replace("///", "//")))
                .doesNotContain(IMPORT);
    }
}

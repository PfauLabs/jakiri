package io.pfaulabs.jakiri.semantic;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import javax.tools.JavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

final class InMemoryFileManagerTest {
    /// On Windows, annotation processors write `\\r\\n`. The offsets of javac have to fit the text that the rules read.
    @Test
    void javacReadsGeneratedSourcesWithTheLineEndsThatTheRulesSee() throws IOException {
        var standard = ToolProvider.getSystemJavaCompiler().getStandardFileManager(null, Locale.ROOT, UTF_8);
        try (var files = new InMemoryFileManager(standard, List.of(), true)) {
            var source = files.getJavaFileForOutput(
                    StandardLocation.SOURCE_OUTPUT, "demo.Made", JavaFileObject.Kind.SOURCE, null);
            try (var out = source.openWriter()) {
                out.write("class Made {\r\n}\r\n");
            }

            assertThat(source.getCharContent(true)).hasToString("class Made {\n}\n");
            assertThat(JavacOptions.readCharContentSafe(source)).isEqualTo("class Made {\n}\n");
        }
    }
}

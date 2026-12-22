package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

final class NeverAssignedFieldRuleTest {
    private static List<Finding.Item> check(Path dir, String fields, String mainBody) throws IOException {
        var client = """
                package demo;
                class Client {
                    %s
                    void stop() { if (session != null) { session.run(); } }
                }
                """.formatted(fields);
        var main = """
                package demo;
                public final class Main {
                    static <T> T read(String s, Class<T> type) { return null; }
                    public static void main(String[] args) throws Exception { Client c = new Client(); c.stop(); %s }
                }
                """.formatted(mainBody);
        return TestModels.analyzeSingleProject(
                        dir,
                        Map.of("demo/Client.java", client, "demo/Main.java", main),
                        Map.of(),
                        false,
                        "never-assigned-field")
                .findings();
    }

    @Test
    void reportsFieldThatIsReadButNeverAssigned(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "Runnable session;", "")).singleElement().satisfies(f -> {
            assertThat(f.message())
                    .isEqualTo("field `demo.Client.session` is read but never assigned, so it is always `null`");
            assertThat(f.evidence())
                    .containsExactly(
                            "2 production read(s): src/main/java/demo/Client.java:4:23, src/main/java/demo/Client.java:4:42",
                            "nothing in the build assigns it, tests included");
        });
    }

    @Test
    void reportsFieldThatIsOnlyEverSetToNull(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "Runnable session = null;", "c.session = null;"))
                .singleElement()
                .satisfies(f -> assertThat(f.evidence().getLast())
                        .startsWith("every assignment in the build sets it to `null`"));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Runnable session;                                      | c.session = () -> {};",
                "Runnable session = () -> {};                           | ''",
                "Runnable session; void open(Runnable r) { session = r; } | ''",
                "@Inject Runnable session; @interface Inject {}         | ''",
                "Runnable session;                                      | read(args[0], Client.class);",
                "Runnable session;                                      | Client.class.getDeclaredField(\"session\");",
                "Runnable session; native void open();                  | ''",
            })
    void staysSilentWhenSomethingMayAssignIt(String fields, String mainBody, @TempDir Path dir) throws IOException {
        assertThat(check(dir, fields, mainBody)).isEmpty();
    }
}

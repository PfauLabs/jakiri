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
import org.junit.jupiter.params.provider.ValueSource;

final class TestOnlyCodeRuleTest {
    private static final String MAIN = """
            package demo;
            public final class Main { public static void main(String[] args) { new Store().save(args[0]); } }
            """;

    private static List<Finding.Item> check(Path dir, String member, String testBody, boolean library)
            throws IOException {
        var store = "package demo;\npublic class Store {\n  private int n;\n  public void save(String s) { n++; }\n  "
                + member + "\n}\n";
        var redactor = "package demo;\nclass Redactor { static String redact(String s) { return s.trim(); } }\n";
        var test = "package demo;\nclass StoreTest { void t() { " + testBody + " } }\n";
        return TestModels.analyzeSingleProject(
                        dir,
                        Map.of("demo/Main.java", MAIN, "demo/Store.java", store, "demo/Redactor.java", redactor),
                        Map.of("demo/StoreTest.java", test),
                        library,
                        "test-only-code")
                .findings();
    }

    @Test
    void reportsMethodThatIsTestedAndNeverWired(@TempDir Path dir) throws IOException {
        var findings = check(
                dir,
                "public void cleanup() { drop(); } private void drop() { n = 0; }",
                "new Store().cleanup();",
                false);

        assertThat(findings).singleElement().satisfies(f -> {
            assertThat(f.message()).isEqualTo("method `demo.Store.cleanup` is used only by tests");
            assertThat(f.evidence().getFirst())
                    .isEqualTo("1 reference(s) from tests: src/test/java/demo/StoreTest.java:2:30");
        });
    }

    @Test
    void reportsWholeClassOnce(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "", "Redactor.redact(\" a\");", false))
                .extracting(Finding.Item::message)
                .containsExactly("type `demo.Redactor` is used only by tests");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "public void clearForTests() { n = 0; }",
                "void cleanup() { n = 0; }",
                "// for unit tests only\n public void cleanup() { n = 0; }",
                "/** Starts afresh; used by tests. */ public void cleanup() { n = 0; }",
                "public int getN() { return n; }",
                "@VisibleForTesting public void cleanup() { n = 0; } @interface VisibleForTesting { }",
                "public void cleanup() { n = 0; } @Override public String toString() { cleanup(); return \"\"; }",
            })
    void staysSilentOnTestHooksAccessorsAndCodeProductionReaches(String member, @TempDir Path dir) throws IOException {
        var name = member.contains("clearForTests") ? "clearForTests" : member.contains("getN") ? "getN" : "cleanup";

        assertThat(check(dir, member, "new Store()." + name + "();", false)).isEmpty();
    }

    @Test
    void staysSilentOnPublishedApi(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "public void cleanup() { n = 0; }", "new Store().cleanup();", true))
                .isEmpty();
    }

    @Test
    void namesProductionCallerThatNeverRunsItself(@TempDir Path dir) throws IOException {
        var member = "public void cleanup() { n = 0; } private void idle() { cleanup(); }";

        assertThat(check(dir, member, "new Store().cleanup();", false))
                .singleElement()
                .satisfies(
                        f -> assertThat(f.evidence().getLast())
                                .startsWith(
                                        "production code mentions it only where nothing runs: src/main/java/demo/Store.java:5"));
    }

    @Test
    void fxmlHandlerAndWhatItCallsAreInUse(@TempDir Path dir) throws IOException {
        var fxml = "package javafx.fxml;\npublic @interface FXML { }\n";
        var controller = """
                package demo;
                public class Notes {
                    @javafx.fxml.FXML private void handleSave() { new Model().save(); }
                }
                class Model { public void save() { } }
                """;
        var main = """
                package demo;
                public final class Main {
                    public static void main(String[] args) { new Notes(); }
                }
                """;
        var test = "package demo;\nclass ModelTest { void t() { new Model().save(); } }\n";
        var files = Map.of("javafx/fxml/FXML.java", fxml, "demo/Notes.java", controller, "demo/Main.java", main);

        assertThat(TestModels.analyzeSingleProject(
                                dir, files, Map.of("demo/ModelTest.java", test), false, "test-only-code")
                        .findings())
                .isEmpty();
        assertThat(TestModels.analyzeSingleProject(dir.resolve("b"), files, Map.of(), false, "unwired-code")
                        .findings())
                .isEmpty();
    }

    @Test
    void methodOfUnknownFrameworkIsInUse(@TempDir Path dir) throws IOException {
        var main = """
                package demo;
                public final class Main {
                    @interface Tool { }
                    static class Tools { @Tool public int count(String s) { return new Counter().count(s); } }
                    static class Counter { public int count(String s) { return s.length(); } }
                    public static void main(String[] args) { System.out.println(new Tools()); }
                }
                """;
        var test = "package demo;\nclass CounterTest { void t() { new Main.Counter().count(\"\"); } }\n";

        assertThat(TestModels.analyzeSingleProject(
                                dir,
                                Map.of("demo/Main.java", main),
                                Map.of("demo/CounterTest.java", test),
                                false,
                                "test-only-code")
                        .findings())
                .isEmpty();
        assertThat(TestModels.analyzeSingleProject(
                                dir.resolve("b"),
                                Map.of("demo/Main.java", main.replace("@Tool public", "public")),
                                Map.of("demo/CounterTest.java", test),
                                false,
                                "test-only-code")
                        .findings())
                .isNotEmpty();
    }
}

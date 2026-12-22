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

final class UnproducedVariantRuleTest {
    private static List<Finding.Item> check(Path dir, String members, String mainBody, String test) throws IOException {
        var main = """
                package demo;
                public final class Main {
                    enum Status { DONE, FAILED, SKIPPED }
                    static String show(Status s) {
                        return switch (s) { case DONE -> "done"; case FAILED -> "failed"; case SKIPPED -> "skipped"; };
                    }
                    static Status run(int n) { return n > 1 ? Status.DONE : Status.FAILED; }
                    %s
                    public static void main(String[] args) throws Exception { show(run(args.length)); %s }
                }
                """.formatted(members, mainBody);
        Map<String, String> tests = test.isEmpty()
                ? Map.of()
                : Map.of("demo/MainTest.java", "package demo;\nclass MainTest { void t() { " + test + " } }\n");
        return TestModels.analyzeSingleProject(dir, Map.of("demo/Main.java", main), tests, false, "unproduced-variant")
                .findings();
    }

    @Test
    void reportsEnumConstantThatIsOnlyCheckedFor(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "", "", "")).singleElement().satisfies(f -> {
            assertThat(f.message()).isEqualTo("production code checks for `Status.SKIPPED` but never produces it");
            assertThat(f.evidence())
                    .containsExactly(
                            "1 check(s) that cannot succeed: src/main/java/demo/Main.java:5:80",
                            "nothing produces `Status.SKIPPED`, tests included");
        });
    }

    @Test
    void namesTheTestThatIsTheOnlyProducer(@TempDir Path dir) throws IOException {
        assertThat(check(dir, "", "", "Main.show(Main.Status.SKIPPED);"))
                .singleElement()
                .satisfies(f -> assertThat(f.evidence().getLast())
                        .startsWith("only tests produce `Status.SKIPPED`: src/test/java/demo/MainTest.java:2"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "show(Status.SKIPPED);",
                "show(Status.valueOf(args[0]));",
                "for (Status s : Status.values()) show(s);",
                "java.util.EnumSet.allOf(Status.class).forEach(Main::show);",
                "Class.forName(args[0]).cast(Status.class);",
            })
    void staysSilentWhenProductionMayProduceTheConstant(String mainBody, @TempDir Path dir) throws IOException {
        assertThat(check(dir, "", mainBody, "")).isEmpty();
    }

    @Test
    void reportsExceptionCaughtButNeverThrownAndRecordMatchedButNeverBuilt(@TempDir Path dir) throws IOException {
        var members = """
                static final class LimitException extends RuntimeException { }
                sealed interface Event permits Started, Stopped { }
                record Started(int id) implements Event { }
                record Stopped(int id) implements Event { }
                static int id(Event e) { return switch (e) { case Started s -> s.id(); case Stopped(int id) -> -id; }; }
                """;
        var body = "try { id(new Started(1)); show(Status.SKIPPED); } catch (LimitException e) { throw e; }";

        assertThat(check(dir, members, body, ""))
                .extracting(Finding.Item::message)
                .containsExactly(
                        "production code checks for `LimitException` but never produces it",
                        "production code checks for `Stopped` but never produces it");
    }

    @Test
    void staysSilentWhenSubclassIsProduced(@TempDir Path dir) throws IOException {
        var members = """
                static class AppException extends RuntimeException { }
                static final class NotFound extends AppException { }
                """;
        var body = "try { show(Status.SKIPPED); if (args.length > 3) throw new NotFound(); }"
                + " catch (AppException e) { throw e; }";

        assertThat(check(dir, members, body, "")).isEmpty();
    }

    @Test
    void staysSilentWhenDeserializerFillsTheHolder(@TempDir Path dir) throws IOException {
        var members = "record Payload(Status status) { } static <T> T read(String s, Class<T> type) { return null; }";

        assertThat(check(dir, members, "show(read(args[0], Payload.class).status());", ""))
                .isEmpty();
    }

    @Test
    void staysSilentOnTypeThatOnlyItsOwnEqualsChecks(@TempDir Path dir) throws IOException {
        var members = "static final class Key { public boolean equals(Object o) { return o instanceof Key; }"
                + " public int hashCode() { return 1; } } static int f(Key k) { return k == null ? 0 : k.hashCode(); }";

        assertThat(check(dir, members, "show(Status.SKIPPED); f(null);", "")).isEmpty();
    }

    @Test
    void countsConstantReturnedFromArrowCaseAsProduced(@TempDir Path dir) throws IOException {
        var members = "static Status parse(String s) { return switch (s) { case \"s\" -> Status.SKIPPED;"
                + " default -> Status.DONE; }; }";

        assertThat(check(dir, members, "show(parse(args[0]));", "")).isEmpty();
    }

    @Test
    void staysSilentWhenEveryCheckingObjectStartsWithTheValue(@TempDir Path dir) throws IOException {
        var members = """
                enum Mode { SINGLE, DOUBLE }
                interface Motor { boolean step(); }
                static class Stepper implements Motor {
                    private Mode mode;
                    Stepper() { mode = Mode.SINGLE; }
                    public boolean step() { return mode == Mode.SINGLE; }
                }
                static boolean run(Motor m) { return m.step(); }
                """;

        assertThat(check(dir, members, "show(Status.SKIPPED); run(null);", "")).isEmpty();
        assertThat(check(
                        dir.resolve("b"),
                        members.replace("Mode.SINGLE; }\n}", "Mode.DOUBLE; }\n}"),
                        "show(Status.SKIPPED); run(null);",
                        ""))
                .hasSize(1);
    }
}

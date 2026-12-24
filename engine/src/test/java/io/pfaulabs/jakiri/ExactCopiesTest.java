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
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** What {@code semantic-clone} takes for the same code. */
final class ExactCopiesTest {
    private static List<Finding.Item> check(Path dir, String a, String b) throws IOException {
        var code = "package demo;\nimport java.util.*;\npublic class %s {\n%s\n}\n";
        return TestModels.analyzeSingleProject(
                        dir,
                        Map.of("demo/A.java", code.formatted("A", a), "demo/B.java", code.formatted("B", b)),
                        Map.of(),
                        true,
                        "semantic-clone")
                .findings();
    }

    private static final String SCAN = """
            public static int scan(int[][] rows) {
                int sum = 0;
                outer:
                for (int[] row : rows) {
                    for (int cell : row) { if (cell < 0) { break outer; } sum += cell * 2; }
                }
                return sum;
            }
            """;

    private static final String COUNTER = """
            public static java.util.function.IntSupplier f(int start, int step) {
                return new java.util.function.IntSupplier() {
                    private int value = start;
                    public int getAsInt() { value += step; if (value > 100) { value = start * 2; } return value; }
                };
            }
            """;

    static List<Arguments> copies() {
        return List.of(
                Arguments.of(
                        "braces, parentheses and this",
                        "int n; public int next(int by) { if (by > 2) { return by * 2; } int m = by + 1; return m * m; }",
                        "int n; public int next(int by) { if (by > 2) return (by * 2); final int m = (by + 1); return m * m; }"),
                Arguments.of("helpers and constants that are copies", """
                        private static final int MAX = 40;
                        private static String cut(String s) { return s.length() > MAX ? s.substring(0, MAX) : s; }
                        public static String show(String s) { String t = cut(s.trim()); t = t.replace('a', 'b'); return cut(t + "!"); }
                        """, """
                        private static final int MAX = 40;
                        private static String shorten(String s) { return s.length() > MAX ? s.substring(0, MAX) : s; }
                        public static String print(String s) { String t = shorten(s.trim()); t = t.replace('a', 'b'); return shorten(t + "!"); }
                        """),
                Arguments.of(
                        "recursion",
                        "public static int f(int n) { int m = n - 1; if (m < 1) { return 1; } return n * f(m) + m; }",
                        "public static int g(int n) { int m = n - 1; if (m < 1) { return 1; } return n * g(m) + m; }"),
                Arguments.of(
                        "a short method of three statements",
                        "public OptionalDouble f() { double d = Double.parseDouble(System.lineSeparator()); if (Double.isFinite(d)) { return OptionalDouble.of(d); } return OptionalDouble.empty(); }",
                        "public OptionalDouble g() { double e = Double.parseDouble(System.lineSeparator()); if (Double.isFinite(e)) { return OptionalDouble.of(e); } return OptionalDouble.empty(); }"),
                Arguments.of(
                        "one long expression",
                        "public static List<String> names(List<String> all) { return all.stream().filter(s -> !s.isBlank() && s.length() > 3).map(String::trim).sorted().limit(10).toList(); }",
                        "public static List<String> tags(List<String> in) { return in.stream().filter(t -> !t.isBlank() && t.length() > 3).map(String::trim).sorted().limit(10).toList(); }"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("copies")
    void findsCopies(String what, String a, String b, @TempDir Path dir) throws IOException {
        assertThat(check(dir, a, b)).as(what).isNotEmpty();
    }

    static List<Arguments> notCopies() {
        return List.of(
                Arguments.of("a jump out of another loop", SCAN, SCAN.replace("break outer", "break")),
                Arguments.of("a lock", SCAN, SCAN.replace("static", "static synchronized")),
                Arguments.of(
                        "an array of a size against an array of a value",
                        "public static int f(int n) { int[] a = new int[3]; int m = n * 2 + a.length; return m * m + a[0]; }",
                        "public static int f(int n) { int[] a = new int[] {3}; int m = n * 2 + a.length; return m * m + a[0]; }"),
                Arguments.of(
                        "a class literal",
                        "public static String f(int n) { Class<?> c = int[].class; int m = n * 2 + 1; return c.getName() + m * m; }",
                        "public static String f(int n) { Class<?> c = long[].class; int m = n * 2 + 1; return c.getName() + m * m; }"),
                Arguments.of(
                        "a constant of the same name and another value",
                        "static final int MAX = 3; public static int f(int n) { int m = n * 2 + MAX; m = m * m; return m + MAX * n; }",
                        "static final int MAX = 4; public static int f(int n) { int m = n * 2 + MAX; m = m * m; return m + MAX * n; }"),
                Arguments.of(
                        "helpers of the same name that do something else",
                        "private static int h(int n) { return n + 1; } public static int f(int n) { int m = h(n) * 2; m = m * m; return m + h(m) * n; }",
                        "private static int h(int n) { return n - 1; } public static int f(int n) { int m = h(n) * 2; m = m * m; return m + h(m) * n; }"),
                Arguments.of(
                        "the parameters change places",
                        "public static int f(int a, int b) { int m = a * 2 + 1; m = m * m; return m - b * a; }",
                        "public static int f(int a, int b) { int m = b * 2 + 1; m = m * m; return m - a * b; }"),
                Arguments.of(
                        "this of another object",
                        "Object kept; Runnable f(List<Object> all) { return new Runnable() { public void run() { all.add(this); all.remove(kept); if (all.size() > 3) { all.clear(); } } }; } public Runnable go() { return f(null); }",
                        "Object kept; Runnable f(List<Object> all) { return new Runnable() { public void run() { all.add(B.this); all.remove(kept); if (all.size() > 3) { all.clear(); } } }; } public Runnable go() { return f(null); }"),
                Arguments.of(
                        "a lock in an anonymous class",
                        COUNTER,
                        COUNTER.replace("public int", "public synchronized int")),
                Arguments.of(
                        "a step before the loop against one in each round",
                        "public static int f(int n) { for (n++; ; ) { if (n > 9 || n * 2 == 6) { break; } System.out.println(n); } return n; }",
                        "public static int f(int n) { for (; ; n++) { if (n > 9 || n * 2 == 6) { break; } System.out.println(n); } return n; }"),
                Arguments.of(
                        "entry points",
                        "public static void main(String[] args) { int n = args.length * 2 + 1; n = n * n; System.out.println(n + args[0]); }",
                        "public static void main(String[] args) { int n = args.length * 2 + 1; n = n * n; System.out.println(n + args[0]); }"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("notCopies")
    void tellsApart(String what, String a, String b, @TempDir Path dir) throws IOException {
        assertThat(check(dir, a, b)).as(what).isEmpty();
    }

    @Test
    void namesTheOriginal(@TempDir Path dir) throws IOException {
        assertThat(check(dir, SCAN, SCAN))
                .singleElement()
                .satisfies(f -> assertThat(f.message()).contains("`demo.B.scan` repeats the logic of `demo.A.scan`"));
    }

    static List<Arguments> methodsThatHaveToStay() {
        var body = "{ int n = 0; for (int x : xs) { n += x * 2; } return n > 9 ? n : -n; }";
        return List.of(
                Arguments.of(
                        "a subclass overrides one",
                        "public int before(List<Integer> xs) " + body + " public int after(List<Integer> xs) " + body,
                        "public static class None extends A { @Override public int after(List<Integer> xs) { return 0; } }"),
                Arguments.of(
                        "a framework calls it by its annotation",
                        "@interface Get { String value(); } @Get(\"/a\") public int a(List<Integer> xs) " + body
                                + " @Get(\"/b\") public int b(List<Integer> xs) " + body,
                        ""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("methodsThatHaveToStay")
    void doesNotProposeToRemove(String why, String a, String b, @TempDir Path dir) throws IOException {
        assertThat(check(dir, a, b))
                .as(why)
                .singleElement()
                .satisfies(f ->
                        assertThat(f.fix()).startsWith("extract shared logic").doesNotContain("remove"));
    }

    @Test
    void proposesToRemoveAnOverrideThatChangesNothing(@TempDir Path dir) throws IOException {
        var body = "public int calc(List<Integer> xs) { int n = 1; for (int x : xs) { n += x * 3; } return n + 1; }";

        assertThat(check(dir, body, "public static class C extends A { @Override " + body + " }"))
                .singleElement()
                .satisfies(f -> assertThat(f.fix())
                        .isEqualTo("remove the override `demo.B.C.calc`, which does what `demo.A.calc` does"));
    }
}

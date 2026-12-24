package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

final class RepeatedLogicRuleTest {
    private static final String FAMILY = """
            public static List<Integer> above(List<Double> values, double limit) {
                List<Integer> found = new ArrayList<>(values.size() / 2);
                for (int i = 0; i < values.size(); i++) {
                    if (Math.abs(values.get(i)) > limit) { found.add(i); }
                }
                if (found.isEmpty()) { found.add(values.size()); }
                return found;
            }
            """;

    private static final String HELPER = """
            public static String slug(String title) {
                String text = title.trim().toLowerCase(java.util.Locale.ROOT);
                text = text.replace(' ', '-').replace("--", "-");
                return text.isEmpty() ? "untitled" : text.substring(0, Math.min(40, text.length()));
            }
            """;

    /** Every method is an entry point, so that only the way the code is written matters. */
    private static List<Finding.Item> check(Path dir, String members) throws IOException {
        return check(dir, Map.of("demo/Code.java", "public class Code {\n" + members + "\n}"));
    }

    private static List<Finding.Item> check(Path dir, Map<String, String> files) throws IOException {
        var sources = new TreeMap<String, String>();
        files.forEach((path, code) -> {
            var packageName = path.substring(0, path.lastIndexOf('/')).replace('/', '.');
            sources.put(path, "package " + packageName + ";\nimport java.util.*;\n" + code);
        });
        return TestModels.analyzeSingleProject(dir, sources, Map.of(), true, "repeated-logic")
                .findings();
    }

    @Test
    void namesEachDifferenceOfAFamily(@TempDir Path dir) throws IOException {
        var below = FAMILY.replace("above", "below").replace("> limit", "< limit");

        assertThat(check(dir, FAMILY + below)).singleElement().satisfies(f -> {
            assertThat(f.message()).isEqualTo("`demo.Code.above`, `demo.Code.below` are the same code but for 1 place");
            assertThat(f.fix()).contains("as a method in `Code` with a function for");
        });
    }

    @Test
    void reportsThreeLookAlikesOnce(@TempDir Path dir) throws IOException {
        var source = FAMILY
                + FAMILY.replace("above", "half").replace("/ 2", "/ 3")
                + FAMILY.replace("above", "third").replace("/ 2", "/ 4");

        assertThat(check(dir, source)).singleElement().satisfies(f -> {
            assertThat(f.message()).contains("above", "half", "third", "1 place");
            assertThat(f.evidence()).anyMatch(e -> e.contains("`3` for `2`")).anyMatch(e -> e.contains("`4` for `2`"));
            assertThat(f.fix()).contains("a parameter of type `int` for `2` / `3` / `4`");
        });
    }

    @Test
    void reportsCodeThatWritesOutAMethod(@TempDir Path dir) throws IOException {
        var host = """
                public static void publish(String headline, List<String> feed) {
                    feed.add("new");
                    String clean = headline.trim().toLowerCase(java.util.Locale.ROOT);
                    clean = clean.replace(' ', '-').replace("--", "-");
                    String link = clean.isEmpty() ? "untitled" : clean.substring(0, Math.min(40, clean.length()));
                    feed.add(link);
                    System.out.println(feed);
                }
                """;

        assertThat(check(dir, HELPER + host)).singleElement().satisfies(f -> {
            assertThat(f.message()).isEqualTo("`demo.Code.publish` writes out what `demo.Code.slug` does");
            assertThat(f.evidence()).anyMatch(e -> e.contains("can be `slug(headline)`"));
        });
    }

    private static final String BLOCK = """
                    StringBuilder line = new StringBuilder("[");
                    for (String part : parts) {
                        if (part.isBlank()) { continue; }
                        line.append(part.trim().toUpperCase(Locale.ROOT)).append(',');
                    }
                    line.append(']').append(parts.size());
            """;

    private static String withBlock(String name, String around, String block) {
        return "public static String " + name + "(List<String> parts, Map<String, Integer> seen) {"
                + around.formatted(block) + "}";
    }

    private static final String FIRST = "seen.clear(); %s seen.put(line.toString(), 1); return \"a\" + line;";
    private static final String SECOND =
            "if (seen.containsKey(\"x\")) { return \"\"; } %s int n = seen.size(); for (int i = 0; i < n; i++) { line.append(i); } return line.reverse().toString();";

    @Test
    void reportsABlockThatTwoMethodsShare(@TempDir Path dir) throws IOException {
        assertThat(check(dir, withBlock("a", FIRST, BLOCK) + withBlock("b", SECOND, BLOCK)))
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.message()).isEqualTo("`demo.Code.a`, `demo.Code.b` share 6 lines of code");
                    assertThat(f.fix()).contains("move the statements into a method in `Code`");
                });
    }

    private static final String TWO_VALUES = """
            int n = 0;
            int most = 0;
            for (String part : parts) {
                if (part.isBlank()) { continue; }
                n += part.trim().length() * 2 + part.toUpperCase(Locale.ROOT).length();
                most = Math.max(most, part.trim().length() + part.toLowerCase(Locale.ROOT).length());
            }
            n -= parts.size();
            most -= parts.size();
            """;

    static List<Arguments> alikeButApart() {
        var below = FAMILY.replace("above", "below");
        return List.of(
                Arguments.of("exact copy, for semantic-clone", FAMILY + below),
                Arguments.of(
                        "one of them holds a lock",
                        FAMILY + below.replace("static", "static synchronized").replace("/ 2", "/ 3")),
                Arguments.of("primitive types have no type parameter", """
                        public static int sum(int[] values) { int all = 0; for (int i = 0; i < values.length; i++) { all += values[i] * values[i] + i; } System.out.println(all); return all; }
                        public static long total(long[] values) { long all = 0; for (int i = 0; i < values.length; i++) { all += values[i] * values[i] + i; } System.out.println(all); return all; }
                        """),
                Arguments.of(
                        "the block gives back two values",
                        withBlock("a", "seen.clear(); %s seen.put(\"n\", n); return \"a\" + most;", TWO_VALUES)
                                + withBlock("b", "%s return n > most ? \"b\" + n : seen.toString();", TWO_VALUES)),
                Arguments.of(
                        "the block returns from the method",
                        withBlock("a", FIRST, BLOCK.replace("continue;", "return null;"))
                                + withBlock("b", SECOND, BLOCK.replace("continue;", "return null;"))),
                Arguments.of("the code after the helper's needs its local", HELPER + """
                        public static int publish(String headline) {
                            String clean = headline.trim().toLowerCase(java.util.Locale.ROOT);
                            clean = clean.replace(' ', '-').replace("--", "-");
                            String link = clean.isEmpty() ? "untitled" : clean.substring(0, Math.min(40, clean.length()));
                            return link.length() - clean.length();
                        }
                        """),
                Arguments.of("the argument changes in between", """
                        private int next;
                        public int take() { return next++; }
                        public static String label(int number) { String s = "<" + number + ">"; s = s.concat("-" + number * 2).trim(); return s.isEmpty() ? "none" : s.substring(1) + number; }
                        public void show() { System.out.println(next); String s = "<" + take() + ">"; s = s.concat("-" + take() * 2).trim(); String t = s.isEmpty() ? "none" : s.substring(1) + take(); System.out.println(t); }
                        """),
                Arguments.of("the argument is another one in each round", """
                        private static int seq;
                        static int next() { return seq++; }
                        public static void tagged(List<String> xs, StringBuilder out, int tag) { for (String x : xs) { out.append(tag).append(x.length() * 2); out.append(';').append(x.trim()); } }
                        public static void numbered(List<String> xs, StringBuilder out) { System.out.println(next()); for (String x : xs) { out.append(next()).append(x.length() * 2); out.append(';').append(x.trim()); } }
                        """),
                Arguments.of("the argument runs only if the condition holds", """
                        static int slow(int id) { System.out.println(id); return id; }
                        public static boolean due(boolean on, int age, int max) { return on && age * 2 > max + 7 && max * 3 < 100 && max - 5 > 0; }
                        public static String show(boolean on, int id, int max) { System.out.println(max); if (on && slow(id) * 2 > max + 7 && max * 3 < 100 && max - 5 > 0) { return "due"; } return ""; }
                        """),
                Arguments.of("the helper returns a wider type than its local", """
                        public static Collection<String> clean(List<String> in) { List<String> out = new ArrayList<>(); for (String s : in) { if (!s.isBlank()) { out.add(s.trim() + s.length()); } } return out; }
                        public static String first(List<String> in) { List<String> out = new ArrayList<>(); for (String s : in) { if (!s.isBlank()) { out.add(s.trim() + s.length()); } } return out.isEmpty() ? "" : out.get(0); }
                        """),
                Arguments.of("a void helper has no value to give", """
                        private int total;
                        public void price(int a, int b) { total = a * b + b * 2 - Math.max(a, b) + Math.min(a, b); }
                        public int preview(int a, int b) { System.out.println(b); int p = a * b + b * 2 - Math.max(a, b) + Math.min(a, b); return p; }
                        """),
                Arguments.of("a return in a loop leaves the loop too", """
                        public static void one(StringBuilder out, String s) { if (s.isEmpty()) { return; } out.append(s.trim()); out.append(s.length() * 2); out.append(';'); }
                        public static void all(StringBuilder out, List<String> xs) { for (String s : xs) { if (s.isEmpty()) { return; } out.append(s.trim()); out.append(s.length() * 2); out.append(';'); } }
                        """),
                Arguments.of("the helper gives another type", """
                        public static double mean(int total, int count, int bonus) { return (total + bonus * 2) / (count + 1) - bonus * bonus; }
                        public static int[] report(int total, int count, int bonus) { int avg = (total + bonus * 2) / (count + 1) - bonus * bonus; return new int[] {avg, total}; }
                        """),
                Arguments.of("the helper throws what the host does not", """
                        public static int sum(List<String> xs) throws Exception { int n = 0; for (String x : xs) { n += x.trim().length() * 2; } return n + xs.size(); }
                        public static String text(List<String> xs) { int n = 0; for (String x : xs) { n += x.trim().length() * 2; } int r = n + xs.size(); return "n" + r; }
                        """),
                Arguments.of("the compiler does not know that the helper always throws", """
                        public static void reject(List<String> log, String s) { log.add("bad " + s.trim()); log.add("len " + s.length()); throw new IllegalArgumentException("not a number: " + s); }
                        public static int parse(List<String> log, String s) { if (s.matches("[0-9]+")) { return Integer.parseInt(s); } log.add("bad " + s.trim()); log.add("len " + s.length()); throw new IllegalArgumentException("not a number: " + s); }
                        """),
                Arguments.of("each method recurses into itself", """
                        public static int fact(int n, int k) { if (n <= 1) { return k; } return n * k + fact(n - 1, k + 1) * 2; }
                        public static int noisy(int n, int k) { System.out.println("visit"); System.out.println("n=" + n * 2); if (n <= 1) { return k; } return n * k + noisy(n - 1, k + 1) * 2; }
                        """),
                Arguments.of("no object to call the helper on", """
                        private String prefix = "";
                        public String tag(String name) { String s = name.trim().toLowerCase(Locale.ROOT); s = s.replace(' ', '-').replace("--", "-"); return s.isEmpty() ? "x" : s.substring(0, Math.min(9, s.length())); }
                        public static void run(String name) { String s = name.trim().toLowerCase(Locale.ROOT); s = s.replace(' ', '-').replace("--", "-"); String t = s.isEmpty() ? "x" : s.substring(0, Math.min(9, s.length())); System.out.println(t); }
                        """));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("alikeButApart")
    void staysSilent(String why, String members, @TempDir Path dir) throws IOException {
        assertThat(check(dir, members)).as(why).isEmpty();
    }

    @Test
    void leavesVersionsOfAnApiAlone(@TempDir Path dir) throws IOException {
        var v2 = FAMILY.replace("/ 2", "/ 3");

        assertThat(check(
                        dir,
                        Map.of(
                                "demo/v1/Parser.java", "public class Parser {\n" + FAMILY + "}",
                                "demo/v2/Parser.java", "public class Parser {\n" + v2 + "}")))
                .isEmpty();
    }

    @Test
    void sharesInheritedCallsInTheSuperclass(@TempDir Path dir) throws IOException {
        var show = """
                public String show(List<String> rows) {
                    StringBuilder out = new StringBuilder();
                    for (String row : rows) { out.append(clean(row)).append(clean(row.trim())).append(';').append(row.length()); }
                    if (out.isEmpty()) { out.append("empty"); }
                    return out.toString();
                }
                """;

        assertThat(check(
                        dir,
                        Map.of(
                                "demo/Base.java",
                                        "public class Base { protected String clean(String s) { return s; } }",
                                "demo/A.java", "public class A extends Base {\n" + show + "}",
                                "demo/B.java",
                                        "public class B extends Base {\n"
                                                + show.replace("show", "print").replace("empty", "nothing") + "}")))
                .singleElement()
                .satisfies(
                        f -> assertThat(f.fix()).contains("as a method in `Base` with a parameter of type `String`"));
    }

    @Test
    void proposesASuperclassForClassesThatDifferInTheirOwnMembers(@TempDir Path dir) throws IOException {
        var provider = """
                public class %s {
                    private String key() { return "%s"; }
                    public String url(Map<String, String> config) {
                        String url = config.getOrDefault(key() + ".url", "").trim();
                        if (url.endsWith("/")) { url = url.substring(0, url.length() - 1); }
                        return url.isEmpty() ? "http://" + key() + ".example" : url;
                    }
                }
                """;

        assertThat(check(
                        dir,
                        Map.of(
                                "demo/A.java",
                                provider.formatted("A", "a"),
                                "demo/B.java",
                                provider.formatted("B", "b"))))
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.evidence()).anyMatch(e -> e.endsWith("has `key` of its own"));
                    assertThat(f.fix()).contains("in a common superclass with an abstract `key`");
                });
    }

    @Test
    void takesOneTypeParameterForAllUsesOfAType(@TempDir Path dir) throws IOException {
        var distinct = """
                public static List<Long> longs(List<Long> values) {
                    List<Long> found = new ArrayList<>(values.size());
                    for (Long value : values) {
                        if (value != null && !found.contains(value)) { found.add(value); }
                    }
                    if (found.size() > 100) { found.clear(); }
                    return Collections.unmodifiableList(found);
                }
                """;

        assertThat(check(dir, distinct + distinct.replace("longs", "names").replace("Long", "String")))
                .singleElement()
                .satisfies(f -> assertThat(f.fix()).containsOnlyOnce("a type parameter"));
    }

    @Test
    void saysWhenParametersChangePlaces(@TempDir Path dir) throws IOException {
        var below = FAMILY.replace(
                        "above(List<Double> values, double limit)", "over(double limit, List<Double> values)")
                .replace("/ 2", "/ 3");

        assertThat(check(dir, FAMILY + below)).singleElement().satisfies(f -> {
            assertThat(f.message()).endsWith("but for 1 place");
            assertThat(f.evidence()).anyMatch(e -> e.endsWith("takes its parameters in another order"));
        });
    }

    @Test
    void castsANullThatFitsTwoOverloads(@TempDir Path dir) throws IOException {
        var source = """
                public static String join(List<String> parts, String end) {
                    StringBuilder all = new StringBuilder("<");
                    for (String part : parts) { all.append(part.trim()).append(','); }
                    all.append(Objects.toString(end, ">")).append(parts.size());
                    return all.toString();
                }
                public static String join(List<String> parts, Runnable end) { end.run(); return ""; }
                public static String join(List<String> parts) {
                    StringBuilder all = new StringBuilder("<");
                    for (String part : parts) { all.append(part.trim()).append(','); }
                    all.append(Objects.toString(null, ">")).append(parts.size());
                    return all.toString();
                }
                """;

        assertThat(check(dir, source))
                .singleElement()
                .satisfies(
                        f -> assertThat(f.evidence()).anyMatch(e -> e.endsWith("can be `join(parts, (String) null)`")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"order.lines()", "lines"})
    void passesWhatTheHelperReadsFirst(String lines, @TempDir Path dir) throws IOException {
        var source = """
                public interface Order { List<String> lines(); }
                public static int total(List<String> lines) {
                    int sum = 0;
                    for (String line : lines) { if (!line.isBlank()) { sum += line.trim().length() * 2; } }
                    return sum;
                }
                public static String check(Order order, List<String> lines) {
                    int all = 0;
                    for (String line : %s) { if (!line.isBlank()) { all += line.trim().length() * 2; } }
                    if (all > 100) { throw new IllegalStateException("too long: " + all); }
                    return "ok";
                }
                """.formatted(lines);

        assertThat(check(dir, source))
                .singleElement()
                .satisfies(f ->
                        assertThat(f.message()).isEqualTo("`demo.Code.check` writes out what `demo.Code.total` does"));
    }

    @Test
    void movesAChangedFieldToTheSuperclassOnlyIfThereCanBeOne(@TempDir Path dir) throws IOException {
        var counter = """
                public class %s {
                    private int left = 9;
                    public int take(List<Integer> xs) {
                        int sum = 0;
                        for (int x : xs) { if (left <= 0) { break; } sum += x * 2; left -= x; }
                        System.out.println(sum + left * 2);
                        return sum + %d;
                    }
                }
                """;
        var free = Map.of("demo/A.java", counter.formatted("A", 1), "demo/B.java", counter.formatted("B", 2));
        var bound = Map.of(
                "demo/A.java", counter.formatted("A", 1), "demo/B.java", counter.formatted("B extends Thread", 2));

        assertThat(check(dir.resolve("free"), free))
                .singleElement()
                .satisfies(f -> assertThat(f.fix()).contains("in a common superclass with the field `left`"));
        assertThat(check(dir.resolve("bound"), bound)).isEmpty();
    }

    @Test
    void takesOneFunctionForUnrelatedExpressions(@TempDir Path dir) throws IOException {
        var retry = """
                public static String %s {
                    for (int attempt = 1; ; attempt++) {
                        try {
                            return %s;
                        } catch (IllegalStateException e) {
                            if (attempt >= 3) { throw e; }
                            System.out.println("retry " + attempt + " after " + e.getMessage());
                        }
                    }
                }
                """;

        assertThat(check(
                        dir,
                        retry.formatted("load(Map<Long, String> m, long id)", "m.get(id).trim().concat(\"!\")")
                                + retry.formatted("join(List<String> parts)", "String.join(\",\", parts)")))
                .singleElement()
                .satisfies(f -> assertThat(f.message()).endsWith("are the same code but for 1 place"));
    }
}

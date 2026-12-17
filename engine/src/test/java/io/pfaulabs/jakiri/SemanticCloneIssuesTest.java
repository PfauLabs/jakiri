package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeSingleProject;
import static org.assertj.core.api.Assertions.*;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SemanticCloneIssuesTest {

    private static Path lombokJar() {
        var raw = System.getProperty("jakiri.lombokJar");
        assertThat(raw).as("jakiri.lombokJar system property").isNotBlank();
        var p = Path.of(raw);
        assertThat(p).isRegularFile();
        return p;
    }

    private static Path writeSources(Path base, Map<String, String> files) throws IOException {
        Files.createDirectories(base);
        for (var e : files.entrySet()) {
            var p = base.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
        }
        return base;
    }

    private static Finding.Report analyzeUnits(Path root, List<BuildModel.UnitModel> units) {
        var model = new BuildModel(root, units, Set.of(), List.of(), List.of());
        return Analyzer.analyze(model, Configuration.EMPTY, new TreeSet<>(Set.of("semantic-clone")), null, Map.of(), Set.of())
                .report();
    }

    // Issue #27a: Lombok @NonNull injects null-check statements that must not inflate statement counts
    @Test
    void issue27_lombokNonNullChecksDoNotInflateOneStatementOverrides(@TempDir Path dir) throws IOException {
        var jars = List.of(lombokJar());
        var report = TestModels.analyzeSingleProject(dir, Map.of(
                "demo/Settings.java", """
                        package demo;
                        public interface Settings {
                            boolean setTheme(String user, String value);
                            boolean setLanguage(String user, String value);
                        }
                        """,
                "demo/NoSettings.java", """
                        package demo;
                        import lombok.NonNull;
                        public class NoSettings implements Settings {
                            @Override
                            public boolean setTheme(@NonNull String user, @NonNull String value) {
                                return false;
                            }
                            @Override
                            public boolean setLanguage(@NonNull String user, @NonNull String value) {
                                return false;
                            }
                            public static String fmtA(@NonNull String user, @NonNull String value) {
                                var a = user.trim().toLowerCase();
                                var b = value.trim().toLowerCase();
                                return a + "=" + b;
                            }
                            public static String fmtB(@NonNull String u, @NonNull String v) {
                                var x = u.trim().toLowerCase();
                                var y = v.trim().toLowerCase();
                                return x + "=" + y;
                            }
                        }
                        """,
                "demo/App.java", """
                        package demo;
                        public class App {
                            public static void main(String[] args) {
                                Settings s = new NoSettings();
                                System.out.println(s.setTheme("u", "dark") || s.setLanguage("u", "en"));
                                System.out.println(NoSettings.fmtA("u", "v") + NoSettings.fmtB("u", "v"));
                            }
                        }
                        """
        ), Map.of(), false, jars, jars, 21, Set.of("semantic-clone"));

        // setTheme/setLanguage (1 user stmt + 2 Lombok @NonNull checks) must NOT be flagged,
        // while fmtA/fmtB (3 user stmts + 2 Lombok @NonNull checks) IS flagged with 3 statements (not 5).
        assertThat(report.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.key()).contains("fmtB");
                    assertThat(f.evidence().get(0)).contains("(3 statements)");
                });
    }

    // Issue #27b: Never suggest removing an @Override that implements a distinct interface contract
    @Test
    void issue27_distinctInterfaceOverridesSuggestSharedHelperInsteadOfRemoval(@TempDir Path dir) throws IOException {
        var report = analyzeSingleProject(dir, Map.of(
                "demo/Settings.java", """
                        package demo;
                        public interface Settings {
                            String normalizeTheme(String user, String value);
                            String normalizeLanguage(String user, String value);
                        }
                        """,
                "demo/DefaultSettings.java", """
                        package demo;
                        public class DefaultSettings implements Settings {
                            @Override
                            public String normalizeTheme(String user, String value) {
                                var u = user.trim().toLowerCase();
                                var v = value.trim().toLowerCase();
                                var sep = u.isEmpty() ? "" : ":";
                                return u + sep + v;
                            }
                            @Override
                            public String normalizeLanguage(String user, String value) {
                                var u = user.trim().toLowerCase();
                                var v = value.trim().toLowerCase();
                                var sep = u.isEmpty() ? "" : ":";
                                return u + sep + v;
                            }
                        }
                        """,
                "demo/App.java", """
                        package demo;
                        public class App {
                            public static void main(String[] args) {
                                Settings s = new DefaultSettings();
                                System.out.println(s.normalizeTheme("A", "B") + s.normalizeLanguage("A", "B"));
                            }
                        }
                        """
        ), Map.of(), false, "semantic-clone");

        assertThat(report.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.fix()).contains("extract shared logic");
                    assertThat(f.fix()).doesNotContain("and remove");
                });
    }

    // Issue #33 (Case 1): Sibling overrides of the same inherited method (abstract and concrete) must be skipped
    @Test
    void issue33_skipsSiblingOverridesOfSameInheritedMethod(@TempDir Path dir) throws IOException {
        var report = analyzeSingleProject(dir, Map.of(
                "demo/Filter.java", """
                        package demo;
                        public abstract class Filter {
                            public abstract boolean matches(String input);
                            public String rewrite(String input) {
                                throw new UnsupportedOperationException("not supported");
                            }
                        }
                        """,
                "demo/TagFilter.java", """
                        package demo;
                        public class TagFilter extends Filter {
                            @Override
                            public boolean matches(String input) {
                                var trimmed = input.trim();
                                var lower = trimmed.toLowerCase();
                                var hasColon = lower.indexOf(':') > 0;
                                return hasColon && lower.length() > 3;
                            }
                            @Override
                            public String rewrite(String input) {
                                var trimmed = input.trim();
                                var lower = trimmed.toLowerCase();
                                var clean = lower.replace(' ', '_');
                                return "[" + clean + "]";
                            }
                        }
                        """,
                "demo/NameFilter.java", """
                        package demo;
                        public class NameFilter extends Filter {
                            @Override
                            public boolean matches(String value) {
                                var trimmed = value.trim();
                                var lower = trimmed.toLowerCase();
                                var hasColon = lower.indexOf(':') > 0;
                                return hasColon && lower.length() > 3;
                            }
                            @Override
                            public String rewrite(String value) {
                                var trimmed = value.trim();
                                var lower = trimmed.toLowerCase();
                                var clean = lower.replace(' ', '_');
                                return "[" + clean + "]";
                            }
                        }
                        """,
                "demo/App.java", """
                        package demo;
                        public class App {
                            public static void main(String[] args) {
                                Filter a = new TagFilter();
                                Filter b = new NameFilter();
                                System.out.println(a.matches("a:bc") + " " + b.matches("x:yz"));
                                System.out.println(a.rewrite("a b") + " " + b.rewrite("c d"));
                            }
                        }
                        """
        ), Map.of(), false, "semantic-clone");

        assertThat(report.findings()).isEmpty();
    }

    // Issue #33 (Case 2): Grandchild restoring grandparent behavior over an intermediate override must be skipped
    @Test
    void issue33_skipsGrandchildRestoringGrandparentBehavior(@TempDir Path dir) throws IOException {
        var report = analyzeSingleProject(dir, Map.of(
                "demo/Quota.java", """
                        package demo;
                        public class Quota {
                            protected int adjust(int base, int delta) {
                                var sum = base + delta;
                                var clamped = Math.max(0, sum);
                                var scaled = clamped * 2;
                                return Math.min(scaled, 1000);
                            }
                        }
                        """,
                "demo/StrictQuota.java", """
                        package demo;
                        public class StrictQuota extends Quota {
                            @Override
                            protected int adjust(int base, int delta) {
                                var sum = base + delta;
                                if (sum < 0) {
                                    throw new IllegalArgumentException("negative quota");
                                }
                                return Math.min(sum, 100);
                            }
                        }
                        """,
                "demo/RelaxedQuota.java", """
                        package demo;
                        public class RelaxedQuota extends StrictQuota {
                            @Override
                            public int adjust(int base, int delta) {
                                var sum = base + delta;
                                var clamped = Math.max(0, sum);
                                var scaled = clamped * 2;
                                return Math.min(scaled, 1000);
                            }
                        }
                        """,
                "demo/App.java", """
                        package demo;
                        public class App {
                            public static void main(String[] args) {
                                Quota q1 = new Quota();
                                Quota q2 = new StrictQuota();
                                Quota q3 = new RelaxedQuota();
                                System.out.println(q1.adjust(10, 5) + q2.adjust(10, 5) + q3.adjust(10, 5));
                            }
                        }
                        """
        ), Map.of(), false, "semantic-clone");

        assertThat(report.findings()).isEmpty();
    }

    // Issue #34: Generic type arguments must not be erased during canonicalization,
    // while alpha-renamed method type parameters still match.
    @Test
    void issue34_preservesGenericTypeArgumentsWhileAlphaNormalizingMethodTypeParams(@TempDir Path dir)
            throws IOException {
        var report = analyzeSingleProject(dir, Map.of(
                "demo/Stats.java", """
                        package demo;
                        import java.util.ArrayList;
                        import java.util.Collections;
                        import java.util.List;
                        public class Stats {
                            static double medianOfLongs(List<Long> values) {
                                var sorted = new ArrayList<>(values);
                                Collections.sort(sorted);
                                int n = sorted.size();
                                return n % 2 == 1
                                        ? sorted.get(n / 2)
                                        : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
                            }
                            static double medianOfDoubles(List<Double> values) {
                                var sorted = new ArrayList<>(values);
                                Collections.sort(sorted);
                                int n = sorted.size();
                                return n % 2 == 1
                                        ? sorted.get(n / 2)
                                        : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
                            }
                            static <T extends Comparable<T>> T firstSortedA(List<T> items) {
                                var copy = new ArrayList<>(items);
                                Collections.sort(copy);
                                int mid = copy.size() / 2;
                                return copy.get(mid);
                            }
                            static <E extends Comparable<E>> E firstSortedB(List<E> elems) {
                                var copy = new ArrayList<>(elems);
                                Collections.sort(copy);
                                int mid = copy.size() / 2;
                                return copy.get(mid);
                            }
                            public static void main(String[] args) {
                                System.out.println(medianOfLongs(List.of(1L, 3L, 2L)));
                                System.out.println(medianOfDoubles(List.of(1.0, 3.0, 2.0)));
                                System.out.println(firstSortedA(List.of("b", "a", "c")));
                                System.out.println(firstSortedB(List.of("b", "a", "c")));
                            }
                        }
                        """
        ), Map.of(), false, "semantic-clone");

        assertThat(report.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.key()).contains("firstSortedB");
                    assertThat(f.message()).contains("firstSortedA");
                });
    }

    // Issue #35 (Case 1): Version-shim modules with conflicting versions of a shared external artifact must be skipped
    @Test
    void issue35_skipsVersionShimModulesWithConflictingExternalArtifactVersions(@TempDir Path dir) throws IOException {
        var oldSrc = writeSources(dir.resolve("shim-old/src/main/java"), Map.of(
                "demo/oldshim/TextShim.java", """
                        package demo.oldshim;
                        public class TextShim {
                            public static String shorten(String text, int max) {
                                var trimmed = text.trim();
                                var limit = Math.max(0, max);
                                var cut = trimmed.length() > limit ? trimmed.substring(0, limit) : trimmed;
                                return cut + "...";
                            }
                            public static void main(String[] args) {
                                System.out.println(shorten("hello world", 5));
                            }
                        }
                        """
        ));
        var newSrc = writeSources(dir.resolve("shim-new/src/main/java"), Map.of(
                "demo/newshim/TextShim.java", """
                        package demo.newshim;
                        public class TextShim {
                            public static String shorten(String text, int max) {
                                var trimmed = text.trim();
                                var limit = Math.max(0, max);
                                var cut = trimmed.length() > limit ? trimmed.substring(0, limit) : trimmed;
                                return cut + "...";
                            }
                            public static void main(String[] args) {
                                System.out.println(shorten("hello world", 5));
                            }
                        }
                        """
        ));

        var shimOld = new BuildModel.UnitModel(
                ":shim-old/main", ":shim-old", "main",
                false, false, List.of(oldSrc), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of("org.apache.commons:commons-lang3:3.12.0"),
                21, "21", "21", "UTF-8", List.of()
        );
        var shimNew = new BuildModel.UnitModel(
                ":shim-new/main", ":shim-new", "main",
                false, false, List.of(newSrc), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of("org.apache.commons:commons-lang3:3.17.0"),
                21, "21", "21", "UTF-8", List.of()
        );

        var report = analyzeUnits(dir, List.of(shimOld, shimNew));
        assertThat(report.findings()).isEmpty();
    }

    // Issue #35 (Case 2): Independent modules & private cross-class partners must suggest extracting shared logic,
    // while reachable public static upstream methods still suggest calling them directly.
    @Test
    void issue35_respectsModuleReachabilityAndMemberVisibilityInFixMessage(@TempDir Path dir) throws IOException {
        var clientSrc = writeSources(dir.resolve("client/src/main/java"), Map.of(
                "demo/client/Fights.java", """
                        package demo.client;
                        public class Fights {
                            public static String key(String region, int id) {
                                var norm = region.trim().toLowerCase();
                                var padded = id < 10 ? "0" + id : String.valueOf(id);
                                var prefix = norm.isEmpty() ? "na" : norm;
                                return prefix + ":" + padded;
                            }
                            public static void main(String[] args) {
                                System.out.println(key("eu", 7));
                            }
                        }
                        """
        ));
        var serverSrc = writeSources(dir.resolve("server/src/main/java"), Map.of(
                "demo/server/Fights.java", """
                        package demo.server;
                        public class Fights {
                            public static String key(String region, int id) {
                                var norm = region.trim().toLowerCase();
                                var padded = id < 10 ? "0" + id : String.valueOf(id);
                                var prefix = norm.isEmpty() ? "na" : norm;
                                return prefix + ":" + padded;
                            }
                            public static void main(String[] args) {
                                System.out.println(key("us", 3));
                            }
                        }
                        """
        ));
        var coreSrc = writeSources(dir.resolve("core/src/main/java"), Map.of(
                "demo/core/Prices.java", """
                        package demo.core;
                        public class Prices {
                            public static String fmt(int cents, String cur) {
                                var whole = cents / 100;
                                var rem = Math.abs(cents % 100);
                                var pad = rem < 10 ? "0" + rem : String.valueOf(rem);
                                return whole + "." + pad + " " + cur;
                            }
                        }
                        """,
                "demo/core/PrivateA.java", """
                        package demo.core;
                        public class PrivateA {
                            private static int hashPair(int a, int b) {
                                var x = a * 31 + b;
                                var y = x ^ (x >>> 16);
                                var z = y * 17;
                                return Math.abs(z);
                            }
                            public static int run(int a, int b) { return hashPair(a, b); }
                        }
                        """,
                "demo/core/PrivateB.java", """
                        package demo.core;
                        public class PrivateB {
                            private static int mixPair(int left, int right) {
                                var x = left * 31 + right;
                                var y = x ^ (x >>> 16);
                                var z = y * 17;
                                return Math.abs(z);
                            }
                            public static int run(int a, int b) { return mixPair(a, b); }
                        }
                        """
        ));
        var appSrc = writeSources(dir.resolve("app/src/main/java"), Map.of(
                "demo/app/AppPrices.java", """
                        package demo.app;
                        public class AppPrices {
                            static String fmtLocal(int amount, String currency) {
                                var major = amount / 100;
                                var minor = Math.abs(amount % 100);
                                var frac = minor < 10 ? "0" + minor : String.valueOf(minor);
                                return major + "." + frac + " " + currency;
                            }
                            public static void main(String[] args) {
                                System.out.println(demo.core.Prices.fmt(105, "USD"));
                                System.out.println(fmtLocal(205, "EUR"));
                                System.out.println(demo.core.PrivateA.run(1, 2) + demo.core.PrivateB.run(3, 4));
                            }
                        }
                        """
        ));

        var client = new BuildModel.UnitModel(
                ":client/main", ":client", "main",
                false, false, List.of(clientSrc), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(),
                21, "21", "21", "UTF-8", List.of()
        );
        var server = new BuildModel.UnitModel(
                ":server/main", ":server", "main",
                false, false, List.of(serverSrc), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(),
                21, "21", "21", "UTF-8", List.of()
        );
        var core = new BuildModel.UnitModel(
                ":core/main", ":core", "main",
                false, false, List.of(coreSrc), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(),
                21, "21", "21", "UTF-8", List.of()
        );
        var app = new BuildModel.UnitModel(
                ":app/main", ":app", "main",
                false, false, List.of(appSrc), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(":core/main"), List.of(),
                21, "21", "21", "UTF-8", List.of()
        );

        var report = analyzeUnits(dir, List.of(client, server, core, app));
        assertThat(report.findings()).hasSize(3);

        // 1. Independent modules (:client and :server) -> extract into shared module
        var independent = report.findings().stream()
                .filter(f -> f.key().contains("Fights#key"))
                .findFirst().orElseThrow();
        assertThat(independent.fix())
                .contains("extract shared logic")
                .contains("shared module")
                .doesNotContain("and remove");

        // 2. Private partner in another class -> extract into shared helper (never call private method directly)
        var priv = report.findings().stream()
                .filter(f -> f.key().contains("PrivateB#mixPair"))
                .findFirst().orElseThrow();
        assertThat(priv.fix())
                .contains("extract shared logic")
                .doesNotContain("and remove");

        // 3. :app depends on :core and Prices.fmt is public static -> direct call + remove is valid
        var dep = report.findings().stream()
                .filter(f -> f.key().contains("AppPrices#fmtLocal"))
                .findFirst().orElseThrow();
        assertThat(dep.fix())
                .isEqualTo("call `demo.core.Prices.fmt` instead and remove `fmtLocal`");
    }
}

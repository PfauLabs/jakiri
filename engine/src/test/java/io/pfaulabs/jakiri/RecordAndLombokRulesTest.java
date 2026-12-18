package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.lombokJar;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.api.Fixing;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.ToolError;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RecordAndLombokRulesTest {
    private static final Set<String> LOMBOK_RULES = Set.of(
            "lombok-utility-class",
            "lombok-logger",
            "lombok-data-class",
            "lombok-constructor",
            "lombok-accessor",
            "lombok-standard-methods",
            "lombok-builder");

    private static final String HTTP_REQUEST_SOURCE = """
            package demo;
            public final class HttpRequest {
                private final String url;
                private final int timeout;
                private HttpRequest(String url, int timeout) {
                    this.url = url;
                    this.timeout = timeout;
                }
                public String describe() { return url + ":" + timeout; }
                public static Builder builder() { return new Builder(); }
                public static final class Builder {
                    private String url;
                    private int timeout;
                    public Builder url(String url) { this.url = url; return this; }
                    public Builder timeout(int timeout) { this.timeout = timeout; return this; }
                    public HttpRequest build() { return new HttpRequest(url, timeout); }
                }
            }
            """;

    private static Finding.Report analyze(
            Path dir,
            Map<String, String> mainFiles,
            boolean isLibrary,
            boolean withLombok,
            int release,
            Set<String> rules)
            throws IOException {
        var jars = withLombok ? List.of(lombokJar()) : List.<Path>of();
        return TestModels.analyzeSingleProject(dir, mainFiles, Map.of(), isLibrary, jars, jars, release, rules);
    }

    @Nested
    class ClassCouldBeRecordTests {
        @Test
        void flagsImmutableDataCarriersIncludingCompactCtorValidationAndBeanGettersInApp(@TempDir Path dir)
                throws IOException {
            var report = analyze(
                    dir,
                    Map.of(
                            "demo/Point.java", """
                            package demo;
                            import java.util.List;
                            import java.util.Objects;
                            public class Point {
                                private final int x;
                                private final List<String> tags;
                                public Point(int x, List<String> tags) {
                                    if (x < 0) throw new IllegalArgumentException("x");
                                    this.x = x;
                                    this.tags = List.copyOf(Objects.requireNonNull(tags));
                                }
                                public Point(int x) {
                                    this(x, List.of());
                                }
                                public int getX() { return x; }
                                public List<String> getTags() { return tags; }
                            }
                            """,
                            "demo/Pair.java", """
                            package demo;
                            public final class Pair {
                                public final String left;
                                public final String right;
                                public Pair(String left, String right) {
                                    this.left = left;
                                    this.right = right;
                                }
                            }
                            """,
                            "demo/App.java", """
                            package demo;
                            import java.util.List;
                            public class App {
                                public static void main(String[] args) {
                                    var p = new Point(1, List.of("a"));
                                    var p2 = new Point(2);
                                    var pair = new Pair("l", "r");
                                    System.out.println(p.getX() + p.getTags().size() + p2.getX() + pair.left + pair.right);
                                }
                            }
                            """),
                    false,
                    false,
                    21,
                    Set.of("class-could-be-record"));

            assertThat(report.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder("demo.Point", "demo.Pair");
        }

        @Test
        void staysSilentOnSubclassesMutableEncapsulatedFrameworkAndPublicBeanLibrary(@TempDir Path dir)
                throws IOException {
            var report = analyze(
                    dir,
                    Map.of(
                            "jakarta/persistence/Entity.java",
                            "package jakarta.persistence; public @interface Entity {}",
                            "org/springframework/stereotype/Service.java",
                            "package org.springframework.stereotype; public @interface Service {}",
                            "demo/Base.java",
                            """
                            package demo;
                            public class Base {
                                private final int x;
                                public Base(int x) { this.x = x; }
                                public int x() { return x; }
                            }
                            """,
                            "demo/Sub.java",
                            """
                            package demo;
                            public class Sub extends Base {
                                public Sub(int x) { super(x); }
                            }
                            """,
                            "demo/Mutable.java",
                            """
                            package demo;
                            public class Mutable {
                                private int x;
                                public Mutable(int x) { this.x = x; }
                                public int getX() { return x; }
                            }
                            """,
                            "demo/ConstantPool.java",
                            """
                            package demo;
                            public final class ConstantPool {
                                private final byte[] tags;
                                private final int[] offsets;
                                public ConstantPool(byte[] tags, int[] offsets) {
                                    this.tags = tags;
                                    this.offsets = offsets;
                                }
                                public int size() { return tags.length + offsets.length; }
                            }
                            """,
                            "demo/UserEntity.java",
                            """
                            package demo;
                            import jakarta.persistence.Entity;
                            @Entity
                            public class UserEntity {
                                private final long id;
                                public UserEntity(long id) { this.id = id; }
                                public long getId() { return id; }
                            }
                            """,
                            "demo/OrderService.java",
                            """
                            package demo;
                            import org.springframework.stereotype.Service;
                            @Service
                            public class OrderService {
                                private final String name;
                                public OrderService(String name) { this.name = name; }
                                public String getName() { return name; }
                            }
                            """,
                            "demo/PublicBeanApi.java",
                            """
                            package demo;
                            public final class PublicBeanApi {
                                private final int x;
                                public PublicBeanApi(int x) { this.x = x; }
                                public int getX() { return x; }
                            }
                            """,
                            "demo/PublicFluentApi.java",
                            """
                            package demo;
                            public final class PublicFluentApi {
                                private final int x;
                                public PublicFluentApi(int x) { this.x = x; }
                                public int x() { return x; }
                            }
                            """),
                    true,
                    false,
                    21,
                    Set.of("class-could-be-record"));

            // Only PublicFluentApi should be flagged in a published library (no breaking rename!)
            assertThat(report.findings()).extracting(Finding.Item::key).containsExactly("demo.PublicFluentApi");
        }

        @Test
        void staysSilentOnJava11Unit(@TempDir Path dir) throws IOException {
            var report = analyze(
                    dir,
                    Map.of(
                            "demo/Point.java", """
                            package demo;
                            public final class Point {
                                public final int x;
                                public Point(int x) { this.x = x; }
                            }
                            """,
                            "demo/App.java", """
                            package demo;
                            public class App {
                                public static void main(String[] args) {
                                    System.out.println(new Point(1).x);
                                }
                            }
                            """),
                    false,
                    false,
                    11,
                    Set.of("class-could-be-record"));

            assertThat(report.findings()).isEmpty();
        }
    }

    @Nested
    class LombokRulesWithRealAnnotationProcessorTests {
        @Test
        void emitsZeroLombokFindingsWhenLombokNotOnAnnotationProcessorPath(@TempDir Path dir) throws IOException {
            var report = analyze(
                    dir,
                    Map.of(
                            "demo/Util.java", """
                            package demo;
                            public final class Util {
                                private Util() {}
                                public static int twice(int x) { return x * 2; }
                            }
                            """,
                            "demo/Form.java", """
                            package demo;
                            import java.util.logging.Logger;
                            public class Form {
                                private static final Logger log = Logger.getLogger(Form.class.getName());
                                private String name;
                                public String getName() { return name; }
                                public void setName(String name) { this.name = name; }
                                public void ping() { log.info(name); }
                            }
                            """,
                            "demo/App.java", """
                            package demo;
                            public class App {
                                public static void main(String[] args) {
                                    var f = new Form();
                                    f.setName("a");
                                    f.ping();
                                    System.out.println(Util.twice(1) + f.getName());
                                }
                            }
                            """),
                    false,
                    false,
                    21,
                    LOMBOK_RULES);

            assertThat(report.findings()).isEmpty();
        }

        @Test
        void detectsAllSevenLombokRulesAndHasZeroFalsePositivesOnLombokGeneratedCodeWithoutConfig(@TempDir Path dir)
                throws IOException {
            // Note: NO lombok.config in tempDir — Lombok does NOT add @lombok.Generated!
            var report = analyze(
                    dir,
                    Map.of(
                            // Positive 1: lombok-utility-class
                            "demo/HandUtil.java", """
                            package demo;
                            public final class HandUtil {
                                private HandUtil() {}
                                public static String hi() { return "hi"; }
                            }
                            """,
                            // Negative 1: already @UtilityClass (with static methods/fields)
                            "demo/LombokUtil.java", """
                            package demo;
                            import lombok.experimental.UtilityClass;
                            @UtilityClass
                            public class LombokUtil {
                                public static final int ONE = 1;
                                public static int add(int a) { return a + ONE; }
                            }
                            """,
                            // Positive 2: lombok-logger (@Log) + Positive 4: lombok-constructor
                            // (@RequiredArgsConstructor)
                            "demo/OrderService.java", """
                            package demo;
                            import java.util.logging.Logger;
                            public class OrderService {
                                private static final Logger log = Logger.getLogger(OrderService.class.getName());
                                private final String prefix;
                                public OrderService(String prefix) {
                                    this.prefix = prefix;
                                }
                                public void run() { log.info(prefix); }
                            }
                            """,
                            // Negative 2 & 3: @Log, @Data, @Value, @Builder, @Getter/@Accessors(fluent=true)
                            "demo/CleanLombokBean.java", """
                            package demo;
                            import lombok.Builder;
                            import lombok.Data;
                            import lombok.extern.java.Log;
                            @Log
                            @Data
                            @Builder
                            public class CleanLombokBean {
                                private String a;
                                private int b;
                                public void trace() { log.info(a + b); }
                            }
                            """,
                            "demo/CleanFluentGetter.java", """
                            package demo;
                            import lombok.Getter;
                            import lombok.RequiredArgsConstructor;
                            import lombok.experimental.Accessors;
                            @Getter
                            @Accessors(fluent = true)
                            @RequiredArgsConstructor
                            public class CleanFluentGetter {
                                private final int count;
                            }
                            """,
                            // Positive 3: lombok-data-class (@Data with chained setters)
                            "demo/MutableDto.java", """
                            package demo;
                            public class MutableDto {
                                private String name;
                                private int age;
                                public String getName() { return name; }
                                public MutableDto setName(String name) { this.name = name; return this; }
                                public int getAge() { return age; }
                                public MutableDto setAge(int age) { this.age = age; return this; }
                            }
                            """,
                            // Positive 5: lombok-accessor (INFO) + Positive 6: lombok-standard-methods (INFO)
                            "demo/PartialCarrier.java", """
                            package demo;
                            import java.util.Objects;
                            public class PartialCarrier {
                                private final String id;
                                private int internalCount;
                                public PartialCarrier(String id, int seed) {
                                    this.id = Objects.requireNonNull(id);
                                    this.internalCount = seed + 1;
                                }
                                public String getId() { return id; }
                                @Override
                                public boolean equals(Object o) {
                                    if (this == o) return true;
                                    if (!(o instanceof PartialCarrier that)) return false;
                                    return internalCount == that.internalCount && Objects.equals(id, that.id);
                                }
                                @Override
                                public int hashCode() { return Objects.hash(id, internalCount); }
                                @Override
                                public String toString() {
                                    return "PartialCarrier{id=" + id + ", internalCount=" + internalCount + "}";
                                }
                            }
                            """,
                            // Positive 7: lombok-builder (INFO)
                            "demo/HttpRequest.java", HTTP_REQUEST_SOURCE,
                            // Record candidate (verify non-overlap: ONLY class-could-be-record fires!)
                            "demo/Coord.java", """
                            package demo;
                            public final class Coord {
                                private final int x;
                                private final int y;
                                public Coord(int x, int y) { this.x = x; this.y = y; }
                                public int x() { return x; }
                                public int y() { return y; }
                            }
                            """,
                            "demo/App.java", """
                            package demo;
                            public class App {
                                public static void main(String[] args) {
                                    System.out.println(HandUtil.hi() + LombokUtil.add(1));
                                    new OrderService("p").run();
                                    CleanLombokBean.builder().a("x").b(2).build().trace();
                                    System.out.println(new CleanFluentGetter(3).count());
                                    var dto = new MutableDto().setName("a").setAge(1);
                                    System.out.println(dto.getName() + dto.getAge());
                                    var pc = new PartialCarrier("1", 2);
                                    System.out.println(pc.getId() + pc.toString());
                                    System.out.println(HttpRequest.builder().url("u").timeout(5).build().describe());
                                    var c = new Coord(1, 2);
                                    System.out.println(c.x() + c.y());
                                }
                            }
                            """),
                    false,
                    true,
                    21,
                    allNewRules());

            assertThat(report.findings())
                    .extracting(f -> f.rule().name() + ":" + f.key())
                    .containsExactlyInAnyOrder(
                            "lombok-utility-class:demo.HandUtil",
                            "lombok-logger:demo.OrderService#log",
                            "lombok-constructor:demo.OrderService#<init>(java.lang.String)",
                            "lombok-data-class:demo.MutableDto",
                            "lombok-accessor:demo.PartialCarrier",
                            "lombok-standard-methods:demo.PartialCarrier",
                            "lombok-builder:demo.HttpRequest.Builder",
                            "class-could-be-record:demo.Coord");

            // Verify @Accessors(chain = true) mentioned for chained setters in MutableDto
            var dataFinding = report.findings().stream()
                    .filter(f -> f.rule().name().equals("lombok-data-class"))
                    .findFirst()
                    .orElseThrow();
            assertThat(dataFinding.fix()).contains("@Data").contains("@Accessors(chain = true)");

            // Verify @Log suggested for JUL logger
            var logFinding = report.findings().stream()
                    .filter(f -> f.rule().name().equals("lombok-logger"))
                    .findFirst()
                    .orElseThrow();
            assertThat(logFinding.fix()).contains("@Log");

            // Verify @RequiredArgsConstructor preferred over @AllArgsConstructor
            var ctorFinding = report.findings().stream()
                    .filter(f -> f.rule().name().equals("lombok-constructor"))
                    .findFirst()
                    .orElseThrow();
            assertThat(ctorFinding.fix()).contains("@RequiredArgsConstructor");
        }

        @Test
        void avoidsCorpusFalsePositivesAndPreservesAccessorVisibilityAndStyles(@TempDir Path dir) throws IOException {
            var report = analyze(
                    dir,
                    Map.of(
                            // Mixed standard + fluent + boolean `isX` + package-private visibility
                            "demo/MixedAccessors.java", """
                            package demo;
                            public class MixedAccessors {
                                private final String defaultId;
                                private final boolean isResolved;
                                private final boolean hasProvider;
                                private String tag;
                                public MixedAccessors(String defaultId, boolean isResolved, boolean hasProvider) {
                                    if (defaultId == null) throw new IllegalArgumentException();
                                    this.defaultId = defaultId;
                                    this.isResolved = isResolved;
                                    this.hasProvider = hasProvider;
                                }
                                public String getDefaultId() { return defaultId; }
                                public boolean isResolved() { return isResolved; }
                                public boolean hasProvider() { return hasProvider; }
                                void setTag(String tag) { this.tag = tag; }
                                String getTag() { return tag; }
                            }
                            """,
                            // Exception with empty + super(msg) ctors must NOT trigger @NoArgsConstructor
                            "demo/DomainException.java", """
                            package demo;
                            public class DomainException extends RuntimeException {
                                public DomainException() { super(); }
                                public DomainException(String message) { super(message); }
                            }
                            """,
                            // Custom toString format (label != fieldName) must NOT trigger @ToString
                            "demo/CustomToString.java", """
                            package demo;
                            public class CustomToString {
                                private final String pluginLocation;
                                public CustomToString(String pluginLocation) {
                                    if (pluginLocation == null) throw new IllegalArgumentException();
                                    this.pluginLocation = pluginLocation;
                                }
                                @Override
                                public String toString() {
                                    return "CustomToString[location=" + pluginLocation + "] ";
                                }
                            }
                            """,
                            // Single-field handle wrapper without Object methods must NOT trigger @Value (uses
                            // @RequiredArgsConstructor/@Getter)
                            "demo/TxHandle.java", """
                            package demo;
                            public class TxHandle {
                                private final Object ctx;
                                public TxHandle(Object ctx) { this.ctx = ctx; }
                                public Object getCtx() { return ctx; }
                            }
                            """,
                            "demo/App.java", """
                            package demo;
                            import lombok.experimental.UtilityClass;
                            public class App {
                                @UtilityClass
                                private static final class NestedUtil {
                                    static int one() { return 1; }
                                }
                                public static void main(String[] args) {
                                    var m = new MixedAccessors("id", true, false);
                                    m.setTag("t");
                                    var ex = new DomainException();
                                    var ex2 = new DomainException("boom");
                                    var c = new CustomToString("/tmp");
                                    var tx = new TxHandle("ctx");
                                    System.out.println(NestedUtil.one() + m.getDefaultId() + m.isResolved()
                                            + m.hasProvider() + m.getTag() + ex + ex2 + c + tx.getCtx());
                                }
                            }
                            """),
                    true,
                    true,
                    21,
                    allNewRules());

            // No @NoArgsConstructor on DomainException, no @ToString on CustomToString, no @Value on TxHandle
            assertThat(report.findings()).noneMatch(f -> f.key().contains("DomainException"));
            assertThat(report.findings()).noneMatch(f -> f.rule().name().equals("lombok-standard-methods"));
            assertThat(report.findings()).noneMatch(f -> f.rule().name().equals("lombok-data-class"));

            // TxHandle gets @RequiredArgsConstructor + @Getter instead of @Value
            assertThat(report.findings())
                    .anyMatch(f -> f.rule().name().equals("lombok-constructor")
                            && f.key().contains("TxHandle"))
                    .anyMatch(f ->
                            f.rule().name().equals("lombok-accessor") && f.key().contains("TxHandle"));

            // MixedAccessors separates standard `@Getter` (defaultId, isResolved), fluent `@Getter @Accessors(fluent =
            // true)`
            // (hasProvider), package-private `@Getter(AccessLevel.PACKAGE)` (tag), and `@Setter(AccessLevel.PACKAGE)`
            // (tag)
            var mixedAcc = report.findings().stream()
                    .filter(f ->
                            f.rule().name().equals("lombok-accessor") && f.key().contains("MixedAccessors"))
                    .findFirst()
                    .orElseThrow();
            assertThat(mixedAcc.fix())
                    .contains("field-level `@Getter` on `defaultId`, `isResolved`")
                    .contains("field-level `@Getter @Accessors(fluent = true)` on `hasProvider`")
                    .contains("field-level `@Getter(AccessLevel.PACKAGE)` on `tag`")
                    .contains("class-level `@Setter(AccessLevel.PACKAGE)`");
        }
    }

    @Nested
    class InfoSeverityAndIgnoreProfilesTests {
        @Test
        void infoOnlyFindingsExitCleanAndRenderInfoInTextJsonAndNoteInSarif(@TempDir Path dir) throws IOException {
            Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"info-demo\"\n");
            var srcDir = dir.resolve("src/main/java/demo");
            Files.createDirectories(srcDir);
            Files.writeString(srcDir.resolve("HttpRequest.java"), HTTP_REQUEST_SOURCE);
            Files.writeString(srcDir.resolve("App.java"), """
                    package demo;
                    public class App {
                        public static void main(String[] args) {
                            System.out.println(HttpRequest.builder().url("u").timeout(5).build().describe());
                        }
                    }
                    """);

            var modelDir = dir.resolve("model");
            var lombokArray = "[\"" + lombokJar().toString().replace("\\", "\\\\") + "\"]";
            TestModels.writeModelJson(
                    modelDir,
                    "root.json",
                    ":",
                    dir,
                    dir.resolve("src/main/java"),
                    "[]",
                    false,
                    lombokArray,
                    lombokArray);

            // INFO-only exits 0 while still rendering text output
            var textOut = runCheck(dir, modelDir, "text", List.of(), List.of("lombok-builder"), true);
            assertThat(textOut.exitCode()).isEqualTo(EngineRunner.EXIT_CLEAN);
            assertThat(textOut.stdout()).contains("info[lombok-builder]").contains("\u001B[1;36minfo[lombok-builder]");

            // JSON emits "severity": "info"
            var jsonOut = runCheck(dir, modelDir, "json", List.of(), List.of("lombok-builder"), false);
            assertThat(jsonOut.exitCode()).isEqualTo(EngineRunner.EXIT_CLEAN);
            var json = Json.parseObject(jsonOut.stdout());
            assertThat(json.intOr("count", -1)).isEqualTo(1);
            var f0 = (Json.Obj) json.array("findings").items().get(0);
            assertThat(f0.requireString("severity")).isEqualTo("info");

            // SARIF maps INFO to "note"
            var sarifOut = runCheck(dir, modelDir, "sarif", List.of(), List.of("lombok-builder"), false);
            assertThat(sarifOut.exitCode()).isEqualTo(EngineRunner.EXIT_CLEAN);
            var sarif = Json.parseObject(sarifOut.stdout());
            var run = (Json.Obj) sarif.array("runs").items().get(0);
            var r0 = (Json.Obj) run.array("results").items().get(0);
            assertThat(r0.requireString("level")).isEqualTo("note");

            // --ignore-profile lombok suppresses the finding cleanly
            var ignored = runCheck(
                    dir, modelDir, "text", List.of("lombok", "architecture", "experimental"), List.of(), false);
            assertThat(ignored.exitCode()).isEqualTo(EngineRunner.EXIT_CLEAN);
            assertThat(ignored.stdout()).doesNotContain("lombok-builder");

            // Mixed INFO + WARNING exits 1 (EXIT_FINDINGS)
            Files.writeString(srcDir.resolve("Util.java"), """
                    package demo;
                    final class Util {
                        private Util() {}
                        static int one() { return 1; }
                    }
                    """);
            Files.writeString(srcDir.resolve("App.java"), """
                    package demo;
                    public class App {
                        public static void main(String[] args) {
                            System.out.println(Util.one() + HttpRequest.builder().url("u").timeout(5).build().describe());
                        }
                    }
                    """);
            var mixed = runCheck(
                    dir, modelDir, "text", List.of(), List.of("lombok-builder", "lombok-utility-class"), false);
            assertThat(mixed.exitCode()).isEqualTo(EngineRunner.EXIT_FINDINGS);
            assertThat(mixed.stdout()).contains("info[lombok-builder]", "warning[lombok-utility-class]");
        }

        private static Outcome runCheck(
                Path dir,
                Path modelDir,
                String format,
                List<String> ignoreProfiles,
                List<String> only,
                boolean useColor) {
            return EngineRunner.execute(
                    new Request(
                            dir.toString(),
                            modelDir.toString(),
                            format,
                            null,
                            ignoreProfiles,
                            only,
                            List.of(),
                            List.of(),
                            null,
                            null,
                            null,
                            new Fixing(false, false, false),
                            false),
                    useColor,
                    false);
        }

        @Test
        void ignoreProfilesConfigAndValidation(@TempDir Path dir) throws IOException {
            Files.writeString(dir.resolve("jakiri.toml"), """
                    ignore_profiles = ["lombok"]

                    [rules.lombok-logger]
                    enabled = true
                    """);

            var cfg = Config.resolve(dir, null);
            assertThat(cfg.ignoreProfiles()).containsExactly("lombok");

            var selected = Config.selectRules(cfg, null, List.of(), List.of(), List.of());
            assertThat(selected)
                    .contains("unwired-code", "class-could-be-record", "lombok-logger")
                    .doesNotContain("lombok-utility-class", "lombok-data-class", "lombok-builder");

            // CLI --ignore-profile overrides config ignore_profiles
            var cliOverride = Config.selectRules(cfg, null, List.of("experimental"), List.of(), List.of());
            assertThat(cliOverride)
                    .contains("lombok-utility-class", "unwired-code")
                    .doesNotContain("pass-through", "silent-exception");

            // Rejects "all" and unknown profile names
            assertThatThrownBy(
                            () -> Config.selectRules(Configuration.EMPTY, null, List.of("all"), List.of(), List.of()))
                    .isInstanceOf(ToolError.class)
                    .hasMessageContaining("unknown ignored profile");
            assertThatThrownBy(
                            () -> Config.selectRules(Configuration.EMPTY, null, List.of("bogus"), List.of(), List.of()))
                    .isInstanceOf(ToolError.class)
                    .hasMessageContaining("unknown ignored profile");
        }
    }

    private static Set<String> allNewRules() {
        var rules = new TreeSet<>(LOMBOK_RULES);
        rules.add("class-could-be-record");
        return rules;
    }
}

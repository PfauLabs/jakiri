package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeSingleProject;
import static io.pfaulabs.jakiri.TestModels.lombokJar;
import static io.pfaulabs.jakiri.TestModels.singleUnitModel;
import static io.pfaulabs.jakiri.TestModels.writeSources;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class OverwideVisibilityIssuesTest {
    private static final String RULE = "overwide-visibility";

    @Nested
    class Issue45ExposurePropagation {
        @Test
        void reportsAndFixesNestedRecordOnlyExposedThroughNarrowableMethod(@TempDir Path dir) throws IOException {
            var mainSrc = dir.resolve("src/main/java");
            writeSources(
                    mainSrc,
                    Map.of(
                            "demo/app/Main.java", """
                            package demo.app;

                            import demo.store.Reader;

                            public final class Main {
                                private Main() {}

                                public static void main(String[] args) {
                                    Reader reader = new Reader();
                                    System.out.println(reader.count(args));
                                }
                            }
                            """,
                            "demo/store/Reader.java", """
                            package demo.store;

                            import java.util.ArrayList;
                            import java.util.List;

                            public final class Reader {
                                public int count(String[] args) {
                                    int total = 0;
                                    for (Entry entry : read(args)) {
                                        total += entry.size();
                                    }
                                    return total;
                                }

                                public List<Entry> read(String[] args) {
                                    List<Entry> result = new ArrayList<>();
                                    for (String arg : args) {
                                        result.add(new Entry(arg, arg.length()));
                                    }
                                    return result;
                                }

                                public record Entry(String name, int size) {}
                            }
                            """));

            var model = singleUnitModel(dir);
            var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of(RULE), null, Map.of(), Set.of())
                    .report();
            assertThat(report.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder("demo.store.Reader#read(java.lang.String[])", "demo.store.Reader.Entry");

            var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of(RULE), null, false, true);
            assertThat(summary.broken()).isEmpty();
            assertThat(summary.fixedFindings()).isEqualTo(2);
            assertThat(summary.left().findings()).isEmpty();
            var readerAfter = Files.readString(mainSrc.resolve("demo/store/Reader.java"));
            assertThat(readerAfter)
                    .contains("private List<Entry> read(String[] args)")
                    .contains("private record Entry(String name, int size)");
        }

        @Test
        void reportsAndFixesTopLevelTypesOnlyExposedThroughNarrowableMembersAndGenericArgs(@TempDir Path dir)
                throws IOException {
            var mainSrc = dir.resolve("src/main/java");
            writeSources(
                    mainSrc,
                    Map.of(
                            "demo/Main.java", """
                            package demo;

                            import demo.api.Service;

                            public final class Main {
                                private Main() {}

                                public static void main(String[] args) {
                                    System.out.println(Service.create().run());
                                }
                            }
                            """,
                            "demo/api/Entry.java", """
                            package demo.api;

                            public record Entry(int value) {}
                            """,
                            "demo/api/Helper.java", """
                            package demo.api;

                            public final class Helper {
                                private final int size;

                                Helper(int size) {
                                    this.size = size;
                                }

                                int size() {
                                    return size;
                                }
                            }
                            """,
                            "demo/api/Service.java", """
                            package demo.api;

                            import java.util.Map;

                            public final class Service {
                                private Service() {}

                                public static Service create() {
                                    return new Service();
                                }

                                public int run() {
                                    return helper().size() + table().get("a").value();
                                }

                                public Helper helper() {
                                    return new Helper(2);
                                }

                                public Map<String, Entry> table() {
                                    return Map.of("a", new Entry(3));
                                }
                            }
                            """));

            var model = singleUnitModel(dir);
            var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of(RULE), null, Map.of(), Set.of())
                    .report();
            assertThat(report.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder(
                            "demo.api.Entry",
                            "demo.api.Helper",
                            "demo.api.Service#helper()",
                            "demo.api.Service#table()");

            var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of(RULE), null, false, true);
            assertThat(summary.broken()).isEmpty();
            assertThat(summary.fixedFindings()).isEqualTo(4);
            assertThat(summary.left().findings()).isEmpty();
            assertThat(Files.readString(mainSrc.resolve("demo/api/Entry.java"))).contains("\nrecord Entry(int value)");
            assertThat(Files.readString(mainSrc.resolve("demo/api/Helper.java")))
                    .contains("\nfinal class Helper {");
            assertThat(Files.readString(mainSrc.resolve("demo/api/Service.java")))
                    .contains("private Helper helper()")
                    .contains("private Map<String, Entry> table()");
        }

        @Test
        void neverPropagatesThroughPackagePrivateOrUnusedProtectedMembersWhileKeepingCrossPackageTypesProtected(
                @TempDir Path dir) throws IOException {
            var files = new LinkedHashMap<String, String>();
            files.put("demo/app/Main.java", """
                            package demo.app;

                            import demo.api.BaseService;
                            import demo.api.ExposedOuter;
                            import demo.api.Service;

                            public final class Main {
                                private Main() {}

                                public static void main(String[] args) {
                                    var service = new Service();
                                    var exposedMap = service.exposedTable();
                                    var nested = service.exposedNested();
                                    var sub = new CustomSub();
                                    System.out.println(service.run() + exposedMap.size() + nested.toString() + sub.useProtected());
                                }

                                private static final class CustomSub extends BaseService {
                                    int useProtected() {
                                        return protectedUsed().v();
                                    }
                                }
                            }
                            """);
            files.put("demo/api/Service.java", """
                            package demo.api;

                            import java.util.List;
                            import java.util.Map;

                            public class Service {
                                public int run() {
                                    return pkgHelper().v() + protectedUnused().v() + mid().leaf().v()
                                            + new DeadExposed(3).v()
                                            + new ExposedOuter.SiblingInternal(1).x();
                                }

                                // Package-private member must NEVER expose its signature types cross-package
                                PkgOnly pkgHelper() {
                                    return new PkgOnly(1);
                                }

                                // Protected member never used or overridden cross-package must NOT expose its type
                                protected UnusedProtectedType protectedUnused() {
                                    return new UnusedProtectedType(2);
                                }

                                // Dead public member must NOT expose its signature types
                                public List<DeadExposed> deadMethod() {
                                    return List.of(new DeadExposed(3));
                                }

                                // Multi-hop narrowable chain: Service#mid -> Mid -> Mid#leaf -> Leaf
                                public Mid mid() {
                                    return new Mid();
                                }

                                // Genuinely called cross-package -> must protect ExposedEntry and chained ExposedDetail
                                public Map<String, ExposedEntry> exposedTable() {
                                    return Map.of("k", new ExposedEntry(new ExposedDetail(4)));
                                }

                                // Genuinely called cross-package -> must protect ExposedOuter.ExposedInner AND ExposedOuter
                                public ExposedOuter.ExposedInner exposedNested() {
                                    return new ExposedOuter.ExposedInner(5);
                                }
                            }
                            """);
            files.put("demo/api/BaseService.java", """
                            package demo.api;

                            public class BaseService {
                                protected ProtectedUsedType protectedUsed() {
                                    return new ProtectedUsedType(6);
                                }
                            }
                            """);
            files.put("demo/api/PkgOnly.java", "package demo.api; public record PkgOnly(int v) {}");
            files.put(
                    "demo/api/UnusedProtectedType.java",
                    "package demo.api; public record UnusedProtectedType(int v) {}");
            files.put("demo/api/DeadExposed.java", "package demo.api; public record DeadExposed(int v) {}");
            files.put("demo/api/ProtectedUsedType.java", "package demo.api; public record ProtectedUsedType(int v) {}");
            files.put("demo/api/ExposedDetail.java", "package demo.api; public record ExposedDetail(int v) {}");
            files.put(
                    "demo/api/ExposedEntry.java",
                    "package demo.api; public record ExposedEntry(ExposedDetail detail) {}");
            files.put("demo/api/Mid.java", """
                            package demo.api;

                            public final class Mid {
                                public Leaf leaf() {
                                    return new Leaf(7);
                                }
                            }
                            """);
            files.put("demo/api/Leaf.java", "package demo.api; public record Leaf(int v) {}");
            files.put("demo/api/ExposedOuter.java", """
                            package demo.api;

                            public final class ExposedOuter {
                                private ExposedOuter() {}

                                public record ExposedInner(int x) {}

                                public record SiblingInternal(int x) {}
                            }
                            """);
            var report = analyzeSingleProject(dir, files, Map.of(), false, RULE);

            assertThat(report.findings())
                    .extracting(Finding.Item::key)
                    .contains(
                            "demo.api.PkgOnly",
                            "demo.api.UnusedProtectedType",
                            "demo.api.DeadExposed",
                            "demo.api.Service#mid()",
                            "demo.api.Mid",
                            "demo.api.Mid#leaf()",
                            "demo.api.Leaf",
                            "demo.api.ExposedOuter.SiblingInternal")
                    .doesNotContain(
                            "demo.api.ExposedEntry",
                            "demo.api.ExposedDetail",
                            "demo.api.ProtectedUsedType",
                            "demo.api.ExposedOuter",
                            "demo.api.ExposedOuter.ExposedInner");
        }
    }

    @Nested
    class Issue50AbstractTypesAndConstantBodyEnums {
        @Test
        void reportsAndFixesAbstractClassAndEnumWithConstantBodies(@TempDir Path dir) throws IOException {
            var mainSrc = dir.resolve("src/main/java");
            writeSources(
                    mainSrc,
                    Map.of(
                            "demo/Main.java", """
                            package demo;

                            import demo.shapes.Shapes;

                            public final class Main {
                                private Main() {}

                                public static void main(String[] args) {
                                    System.out.println(Shapes.total());
                                }
                            }
                            """,
                            "demo/shapes/Color.java", """
                            package demo.shapes;

                            public enum Color {
                                RED, GREEN
                            }
                            """,
                            "demo/shapes/Shape.java", """
                            package demo.shapes;

                            public abstract class Shape {
                                public abstract int area();
                            }
                            """,
                            "demo/shapes/Line.java", """
                            package demo.shapes;

                            final class Line extends Shape {
                                @Override
                                public int area() {
                                    return 0;
                                }
                            }
                            """,
                            "demo/shapes/Square.java", """
                            package demo.shapes;

                            final class Square extends Shape {
                                private final int side;

                                Square(int side) {
                                    this.side = side;
                                }

                                @Override
                                public int area() {
                                    return side * side;
                                }
                            }
                            """,
                            "demo/shapes/Unit.java", """
                            package demo.shapes;

                            public enum Unit {
                                METER {
                                    @Override
                                    public int factor() {
                                        return 100;
                                    }
                                },
                                CENTIMETER {
                                    @Override
                                    public int factor() {
                                        return 1;
                                    }
                                };

                                public abstract int factor();
                            }
                            """,
                            "demo/shapes/Shapes.java", """
                            package demo.shapes;

                            public final class Shapes {
                                private Shapes() {}

                                public static int total() {
                                    Shape square = new Square(2);
                                    return square.area() + new Line().area()
                                            + Unit.valueOf("METER").factor() + Color.valueOf("RED").ordinal();
                                }
                            }
                            """));

            var model = singleUnitModel(dir);
            var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of(RULE), null, Map.of(), Set.of())
                    .report();
            // Shape, Unit, and Color are all reported; abstract methods Shape#area() and Unit#factor() stay skipped
            assertThat(report.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder("demo.shapes.Color", "demo.shapes.Shape", "demo.shapes.Unit");

            var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of(RULE), null, false, true);
            assertThat(summary.broken()).isEmpty();
            assertThat(summary.fixedFindings()).isEqualTo(3);
            assertThat(summary.left().findings()).isEmpty();
            assertThat(Files.readString(mainSrc.resolve("demo/shapes/Shape.java")))
                    .contains("\nabstract class Shape {");
            assertThat(Files.readString(mainSrc.resolve("demo/shapes/Unit.java")))
                    .contains("\nenum Unit {");
            assertThat(Files.readString(mainSrc.resolve("demo/shapes/Color.java")))
                    .contains("\nenum Color {");
        }

        @Test
        void protectsAbstractTypesAndInterfacesWithCrossPackageSubclassesWhileReportingPackageInternalInterface(
                @TempDir Path dir) throws IOException {
            var report = analyzeSingleProject(
                    dir,
                    Map.of(
                            "demo/app/Main.java", """
                            package demo.app;

                            import demo.shapes.CrossBase;
                            import demo.shapes.CrossInterface;
                            import demo.shapes.CrossUnit;
                            import demo.shapes.Runner;

                            public final class Main {
                                private Main() {}

                                public static void main(String[] args) {
                                    CrossBase sub = new CrossBase() {
                                        @Override
                                        public int v() {
                                            return 1;
                                        }
                                    };
                                    CrossInterface impl = () -> 2;
                                    System.out.println(sub.v() + impl.v() + CrossUnit.ONE.v() + Runner.run());
                                }
                            }
                            """,
                            "demo/shapes/CrossBase.java", """
                            package demo.shapes;

                            public abstract class CrossBase {
                                public abstract int v();
                            }
                            """,
                            "demo/shapes/CrossInterface.java", """
                            package demo.shapes;

                            public interface CrossInterface {
                                int v();
                            }
                            """,
                            "demo/shapes/CrossUnit.java", """
                            package demo.shapes;

                            public enum CrossUnit {
                                ONE {
                                    @Override
                                    public int v() {
                                        return 1;
                                    }
                                };

                                public abstract int v();
                            }
                            """,
                            "demo/shapes/InternalOp.java", """
                            package demo.shapes;

                            public interface InternalOp {
                                int apply();
                            }
                            """,
                            "demo/shapes/Runner.java", """
                            package demo.shapes;

                            public final class Runner {
                                private Runner() {}

                                public static int run() {
                                    InternalOp op = () -> 42;
                                    return op.apply();
                                }
                            }
                            """),
                    Map.of(),
                    false,
                    RULE);

            assertThat(report.findings()).extracting(Finding.Item::key).containsExactly("demo.shapes.InternalOp");
        }
    }

    @Nested
    class Issue51InertVsFrameworkAnnotations {
        @Test
        void reportsMethodsAnnotatedWithLombokNonNullAndJetbrainsNotNullAndFixesCleanly(@TempDir Path dir)
                throws IOException {
            var mainSrc = dir.resolve("src/main/java");
            writeSources(
                    mainSrc,
                    Map.of(
                            "org/jetbrains/annotations/NotNull.java", """
                            package org.jetbrains.annotations;
                            import java.lang.annotation.*;
                            @Retention(RetentionPolicy.CLASS)
                            @Target({ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER, ElementType.TYPE_USE})
                            public @interface NotNull {}
                            """,
                            "demo/app/Main.java", """
                            package demo.app;

                            import demo.store.Store;

                            public final class Main {
                                private Main() {}

                                public static void main(String[] args) {
                                    System.out.println(new Store().describe(args));
                                }
                            }
                            """,
                            "demo/store/Formatter.java", """
                            package demo.store;

                            import lombok.NonNull;
                            import org.jetbrains.annotations.NotNull;

                            public final class Formatter {
                                public String plain(String[] args) {
                                    return String.join(",", args);
                                }

                                @NonNull public String lombokNonNull(String[] args) {
                                    return String.join(";", args);
                                }

                                @NotNull public String jetbrainsNotNull(String[] args) {
                                    return String.join(":", args);
                                }
                            }
                            """,
                            "demo/store/Store.java", """
                            package demo.store;

                            public final class Store {
                                private final Formatter formatter = new Formatter();

                                public String describe(String[] args) {
                                    return formatter.plain(args)
                                            + formatter.lombokNonNull(args)
                                            + formatter.jetbrainsNotNull(args);
                                }
                            }
                            """));

            var jars = List.of(lombokJar());
            var unit = new BuildModel.UnitModel(
                    ":/main",
                    ":",
                    "main",
                    false,
                    false,
                    List.of(mainSrc),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    jars,
                    jars,
                    List.of(),
                    List.of(),
                    21,
                    "21",
                    "21",
                    "UTF-8",
                    List.of());
            var model = new BuildModel(dir, List.of(unit), Set.of(), List.of(), List.of());

            var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of(RULE), null, Map.of(), Set.of())
                    .report();
            assertThat(report.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder(
                            "demo.store.Formatter",
                            "demo.store.Formatter#plain(java.lang.String[])",
                            "demo.store.Formatter#lombokNonNull(java.lang.String[])",
                            "demo.store.Formatter#jetbrainsNotNull(java.lang.String[])");

            var summary = Fix.run(dir, model, Configuration.EMPTY, Set.of(RULE), null, false, true);
            assertThat(summary.broken()).isEmpty();
            assertThat(summary.fixedFindings()).isEqualTo(4);
            assertThat(summary.left().findings()).isEmpty();
        }

        @Test
        void ignoresInertNullabilityStaticAnalysisAndLombokAnnotationsWhileKeepingFrameworkAnnotationsProtected(
                @TempDir Path dir) throws IOException {
            var files = new LinkedHashMap<String, String>();
            // Inert annotation stubs
            addStubAnno(files, "org.jetbrains.annotations", "Nullable");
            addStubAnno(files, "org.jetbrains.annotations", "NotNull");
            addStubAnno(files, "org.jspecify.annotations", "Nullable");
            addStubAnno(files, "org.jspecify.annotations", "NullMarked");
            addStubAnno(files, "javax.annotation", "Nonnull");
            addStubAnno(files, "jakarta.annotation", "Nullable");
            addStubAnno(files, "org.checkerframework.checker.nullness.qual", "NonNull");
            addStubAnno(files, "edu.umd.cs.findbugs.annotations", "CheckForNull");
            addStubAnno(files, "androidx.annotation", "NonNull");
            addStubAnno(files, "org.springframework.lang", "Nullable");
            addStubAnno(files, "org.eclipse.jdt.annotation", "NonNull");
            addStubAnno(files, "com.google.errorprone.annotations", "CanIgnoreReturnValue");
            addStubAnno(files, "com.google.common.annotations", "VisibleForTesting");
            addStubAnno(files, "io.swagger.v3.oas.annotations.media", "Schema");

            // Framework / non-inert annotation stubs
            addStubAnno(files, "org.springframework.stereotype", "Service");
            addStubAnno(files, "org.springframework.transaction.annotation", "Transactional");
            addStubAnno(files, "org.springframework.cache.annotation", "Cacheable");
            addStubAnno(files, "org.springframework.scheduling.annotation", "Async");
            addStubAnno(files, "org.springframework.security.access.prepost", "PreAuthorize");
            addStubAnno(files, "jakarta.annotation", "PostConstruct");
            addStubAnno(files, "jakarta.inject", "Inject");
            addStubAnno(files, "jakarta.persistence", "Entity");
            addStubAnno(files, "jakarta.validation.constraints", "NotNull");
            addStubAnno(files, "com.fasterxml.jackson.annotation", "JsonCreator");
            addStubAnno(files, "com.fasterxml.jackson.annotation", "JsonProperty");
            addStubAnno(files, "androidx.annotation", "Keep");
            addStubAnno(files, "lombok.extern.jackson", "Jacksonized");
            addStubAnno(files, "demo.custom", "MyHook");
            files.put("demo/custom/MyTx.java", """
                    package demo.custom;
                    import java.lang.annotation.*;
                    import org.springframework.transaction.annotation.Transactional;
                    @Retention(RetentionPolicy.RUNTIME)
                    @Transactional
                    public @interface MyTx {}
                    """);

            // Inert-annotated declarations: ALL should be reported!
            files.put("demo/store/InertHolder.java", """
                    package demo.store;

                    import io.swagger.v3.oas.annotations.media.Schema;
                    import org.jspecify.annotations.NullMarked;

                    @NullMarked
                    @Schema
                    public final class InertHolder {
                        @org.jetbrains.annotations.NotNull public final String tag;

                        @SuppressWarnings("unchecked")
                        public InertHolder(String tag) {
                            this.tag = tag;
                        }

                        @org.jspecify.annotations.Nullable public String jspecify() { return tag; }

                        @javax.annotation.Nonnull
                        public String jsr305() { return tag; }

                        @jakarta.annotation.Nullable public String jakartaNullable() { return tag; }

                        @org.checkerframework.checker.nullness.qual.NonNull public String checker() { return tag; }

                        @edu.umd.cs.findbugs.annotations.CheckForNull
                        public String spotbugs() { return tag; }

                        @androidx.annotation.NonNull public String androidX() { return tag; }

                        @org.springframework.lang.Nullable public String springLang() { return tag; }

                        @org.eclipse.jdt.annotation.NonNull public String eclipse() { return tag; }

                        @Deprecated
                        @com.google.errorprone.annotations.CanIgnoreReturnValue
                        @com.google.common.annotations.VisibleForTesting
                        public String staticAnalysis() { return tag; }
                    }
                    """);

            // Lombok @Getter, @Accessors, @Log on a type & explicit ctor/method (inert) + @NotNull exposing helper (#45
            // + #51)
            files.put("demo/store/InternalLombokBean.java", """
                    package demo.store;

                    import lombok.Getter;
                    import lombok.experimental.Accessors;
                    import lombok.extern.java.Log;

                    @Getter
                    @Accessors(fluent = true)
                    @Log
                    public final class InternalLombokBean {
                        private final int value;

                        public InternalLombokBean(int value) {
                            this.value = value;
                        }

                        public int twice() {
                            log.fine("twice");
                            return value * 2;
                        }
                    }
                    """);
            files.put("demo/store/ExposedFacade.java", """
                    package demo.store;

                    import org.jetbrains.annotations.NotNull;

                    public final class ExposedFacade {
                        public int compute() {
                            return helper().value() + new InternalLombokBean(1).twice();
                        }

                        @NotNull public NotNullReturnHelper helper() {
                            return new NotNullReturnHelper(9);
                        }
                    }
                    """);
            files.put("demo/store/NotNullReturnHelper.java", """
                    package demo.store;

                    public record NotNullReturnHelper(int value) {}
                    """);

            // Framework / non-inert annotated declarations: ALL must stay protected!
            files.put("demo/store/ProtectedService.java", """
                    package demo.store;

                    import com.fasterxml.jackson.annotation.JsonCreator;
                    import com.fasterxml.jackson.annotation.JsonProperty;
                    import demo.custom.MyHook;
                    import demo.custom.MyTx;
                    import jakarta.annotation.PostConstruct;
                    import jakarta.inject.Inject;
                    import org.jetbrains.annotations.NotNull;
                    import org.springframework.cache.annotation.Cacheable;
                    import org.springframework.scheduling.annotation.Async;
                    import org.springframework.security.access.prepost.PreAuthorize;
                    import org.springframework.stereotype.Service;
                    import org.springframework.transaction.annotation.Transactional;

                    @Service
                    public class ProtectedService {
                        @JsonProperty
                        public String jsonField = "x";

                        @jakarta.validation.constraints.NotNull public String validatedField = "y";

                        @Inject
                        public ProtectedService() {}

                        @JsonCreator
                        public ProtectedService(String v) { this.jsonField = v; }

                        @Transactional
                        public String txMethod() { return jsonField; }

                        @NotNull @Cacheable
                        public String mixedCacheable() { return validatedField; }

                        @Async
                        public String asyncMethod() { return "a"; }

                        @PreAuthorize
                        public String securedMethod() { return "s"; }

                        @PostConstruct
                        public void init() {}

                        @MyHook
                        public String customHook() { return "h"; }

                        @MyTx
                        public String metaTxMethod() { return "m"; }

                        @androidx.annotation.Keep
                        public String keepMethod() { return "k"; }
                    }
                    """);
            files.put("demo/store/ProtectedEntity.java", """
                    package demo.store;

                    import jakarta.persistence.Entity;

                    @Entity
                    public class ProtectedEntity {
                        public ProtectedEntity() {}
                    }
                    """);
            files.put("demo/store/JacksonizedDto.java", """
                    package demo.store;

                    import lombok.extern.jackson.Jacksonized;

                    @Jacksonized
                    public class JacksonizedDto {
                        public JacksonizedDto() {}
                    }
                    """);
            files.put("demo/store/StoreDriver.java", """
                    package demo.store;

                    public final class StoreDriver {
                        public String drive() {
                            var h = new InertHolder("t");
                            var s = new ProtectedService();
                            var s2 = new ProtectedService("v");
                            s.init();
                            var e = new ProtectedEntity();
                            var j = new JacksonizedDto();
                            return h.tag + h.jspecify() + h.jsr305() + h.jakartaNullable()
                                    + h.checker() + h.spotbugs() + h.androidX() + h.springLang()
                                    + h.eclipse() + h.staticAnalysis()
                                    + s.txMethod() + s.mixedCacheable() + s.asyncMethod() + s.securedMethod()
                                    + s.customHook() + s.metaTxMethod() + s.keepMethod()
                                    + s2.jsonField + s2.validatedField + e + j;
                        }
                    }
                    """);
            files.put("demo/app/Main.java", """
                    package demo.app;

                    import demo.store.ExposedFacade;
                    import demo.store.StoreDriver;

                    public final class Main {
                        private Main() {}

                        public static void main(String[] args) {
                            System.out.println(new StoreDriver().drive() + new ExposedFacade().compute());
                        }
                    }
                    """);

            var jars = List.of(lombokJar());
            var report = analyzeSingleProject(dir, files, Map.of(), false, jars, jars, 21, Set.of(RULE));
            var keys = report.findings().stream().map(Finding.Item::key).toList();

            assertThat(keys)
                    .contains(
                            "demo.store.InertHolder",
                            "demo.store.InertHolder#tag",
                            "demo.store.InertHolder#<init>(java.lang.String)",
                            "demo.store.InertHolder#jspecify()",
                            "demo.store.InertHolder#jsr305()",
                            "demo.store.InertHolder#jakartaNullable()",
                            "demo.store.InertHolder#checker()",
                            "demo.store.InertHolder#spotbugs()",
                            "demo.store.InertHolder#androidX()",
                            "demo.store.InertHolder#springLang()",
                            "demo.store.InertHolder#eclipse()",
                            "demo.store.InertHolder#staticAnalysis()",
                            "demo.store.InternalLombokBean",
                            "demo.store.InternalLombokBean#<init>(int)",
                            "demo.store.InternalLombokBean#twice()",
                            "demo.store.ExposedFacade#helper()",
                            "demo.store.NotNullReturnHelper")
                    .noneMatch(k -> k.startsWith("demo.store.ProtectedService"))
                    .noneMatch(k -> k.startsWith("demo.store.ProtectedEntity"))
                    .noneMatch(k -> k.startsWith("demo.store.JacksonizedDto"));
        }
    }

    private static void addStubAnno(Map<String, String> files, String pkg, String name) {
        files.put(pkg.replace('.', '/') + "/" + name + ".java", """
                package %s;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface %s {}
                """.formatted(pkg, name));
    }
}

package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeFixture;
import static io.pfaulabs.jakiri.TestModels.analyzeLombokFixture;
import static io.pfaulabs.jakiri.TestModels.copyFixture;
import static io.pfaulabs.jakiri.TestModels.lombokJar;
import static io.pfaulabs.jakiri.TestModels.singleProjectFixtureModel;
import static io.pfaulabs.jakiri.TestModels.singleUnitModel;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
            var mainSrc = copyFixture("overwide-visibility/issue45-nested-record", dir.resolve("src/main/java"));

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
            var mainSrc = copyFixture("overwide-visibility/issue45-top-level-types", dir.resolve("src/main/java"));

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
            var report = analyzeFixture(dir, "overwide-visibility/issue45-propagation-guards", RULE);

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
            var mainSrc = copyFixture("overwide-visibility/issue50-abstract-and-enums", dir.resolve("src/main/java"));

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
            var report = analyzeFixture(dir, "overwide-visibility/issue50-cross-package-subclasses", RULE);

            assertThat(report.findings()).extracting(Finding.Item::key).containsExactly("demo.shapes.InternalOp");
        }
    }

    @Nested
    class Issue51InertVsFrameworkAnnotations {
        @Test
        void reportsMethodsAnnotatedWithLombokNonNullAndJetbrainsNotNullAndFixesCleanly(@TempDir Path dir)
                throws IOException {
            var jars = List.of(lombokJar());
            var model = singleProjectFixtureModel(
                    dir, "overwide-visibility/issue51-lombok-jetbrains", false, jars, jars, 21);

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
            var report = analyzeLombokFixture(dir, "overwide-visibility/issue51-inert-vs-framework", RULE);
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

    @Nested
    class AuditVisibilityFixes {
        @Test
        void protectsClassLiteralReferencedRecordsWhileFlaggingInstantiatedSamePackageRecords(@TempDir Path dir)
                throws IOException {
            var report = analyzeFixture(dir, "overwide-visibility-issues/record-class-literal", RULE);

            assertThat(report.findings()).extracting(Finding.Item::key).containsExactly("demo.api.PlainRecord");
        }

        @Test
        void protectsSerializedDtoTypesAndBeanAccessorsWhileFlaggingArbitraryMethodsAndInternalModels(@TempDir Path dir)
                throws IOException {
            var src = copyFixture("overwide-visibility-issues/serialized-dtos", dir.resolve("src/main/java"));
            var unit = TestModels.unitBuilder(":", "main")
                    .javaDirs(List.of(src))
                    .externalArtifacts(List.of("com.fasterxml.jackson.core:jackson-databind:2.17.1"))
                    .build();
            var model = new BuildModel(dir, List.of(unit), Set.of(), List.of(), List.of());

            var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of(RULE), null, Map.of(), Set.of())
                    .report();
            var keys = report.findings().stream()
                    .map(Finding.Item::key)
                    .filter(k -> k.startsWith("demo."))
                    .toList();

            assertThat(keys)
                    .containsExactlyInAnyOrder(
                            "demo.web.EndpointAvailability#debugHelper()",
                            "demo.web.TaggedChild#extraHelper()",
                            "demo.web.PlainInternalModel",
                            "demo.web.PlainInternalModel#getLabel()",
                            "demo.web.PlainInternalModel#setLabel(java.lang.String)");
        }

        @Test
        void protectsNestedConfigPropertiesAndFrameworkBoundFieldTypesWhileFlaggingNonAccessorsAndInstantiatedTypes(
                @TempDir Path dir) throws IOException {
            var report = analyzeFixture(dir, "overwide-visibility-issues/config-and-bound-fields", RULE);
            var keys = report.findings().stream()
                    .map(Finding.Item::key)
                    .filter(k -> k.startsWith("demo."))
                    .toList();

            assertThat(keys)
                    .containsExactlyInAnyOrder(
                            "demo.cfg.AppProps.Pool#internalHelper()",
                            "demo.cfg.InstantiatedBoundDep",
                            "demo.cfg.PlainUninstantiated");
        }
    }
}

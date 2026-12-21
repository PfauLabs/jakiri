package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeFixture;
import static io.pfaulabs.jakiri.TestModels.copyFixture;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class AuditCatchAsyncTimeTest {

    @Test
    void blockingInAsyncAllowsAllOfJoinInsideAnonymousClassAndFlagsNamedClass(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "audit-catch-async-time/d6-allof-anon", "blocking-in-async");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("okAllOfJoinInAnonymousFunction"))
                .hasSize(2)
                .anySatisfy(k -> assertThat(k).contains("badAnonymousJoinWithoutAllOf"))
                .anySatisfy(k -> assertThat(k).contains("NamedHelper#runAsyncBad"));
    }

    @Test
    void timeInTestSkipsAnonWorkersMethodRefHelpersPollingForLoopsAndPollingNanoTime(@TempDir Path dir)
            throws IOException {
        var report = analyzeFixture(dir, "audit-catch-async-time/d7-time-in-test", "time-in-test");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("ok"))
                .hasSize(5)
                .anySatisfy(k -> assertThat(k).contains("badMixedCallAndMethodRefWorker"))
                .anySatisfy(k -> assertThat(k).contains("badMethodRefWallClock"))
                .anySatisfy(k -> assertThat(k).contains("badFixedCountForLoopSleep"))
                .anySatisfy(k -> assertThat(k).contains("badNanoTimeOutsideLoop"))
                .anySatisfy(k -> assertThat(k).contains("badInstantNowInWhileLoop"));
    }

    @Test
    void timeInTestSkipsMainMethodAndMainOnlyHarnessesButFlagsMixedTestClasses(@TempDir Path dir) throws IOException {
        var report = analyzeFixture(dir, "audit-catch-async-time/d7e-main-harness", "time-in-test");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .allSatisfy(k -> assertThat(k).doesNotContain("MainOnlyHarness").doesNotContain("#main("))
                .hasSize(2)
                .anySatisfy(k -> assertThat(k).contains("MixedMainAndTest#badHelperInMixedTestClass"))
                .anySatisfy(k -> assertThat(k).contains("HelperWithoutMain#badStrayHelper"));
    }

    @Test
    void timeInTestSkipsHarnessSourceSetsJmhJcstressGatlingFuzzAndBenchmarks(@TempDir Path dir) throws IOException {
        var sourceSets = List.of("jmh", "jcstress", "gatling", "fuzz", "benchmarks", "test");
        var units = new ArrayList<BuildModel.UnitModel>();
        for (var ss : sourceSets) {
            var srcDir = copyFixture("audit-catch-async-time/b1-harness", dir.resolve("src/" + ss + "/java"));
            units.add(TestModels.unitBuilder(":", ss)
                    .isTest(true)
                    .javaDirs(List.of(srcDir))
                    .build());
        }
        var model = new BuildModel(dir, units, Set.of(), List.of(), List.of());
        var report = Analyzer.analyze(
                        model, Configuration.EMPTY, new TreeSet<>(Set.of("time-in-test")), null, Map.of(), Set.of())
                .report();

        assertThat(report.findings())
                .singleElement()
                .satisfies(f -> assertThat(f.pos().file()).contains("src/test/java"));
    }
}

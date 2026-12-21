package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class AuditSemanticAndStructuralTest {

    @Test
    void reflectiveFieldAccessKeepsFieldsLiveAndReadExceptFindSetterOnly(@TempDir Path dir) throws IOException {
        var report = TestModels.analyzeFixture(
                dir, "audit-semantic-structural/reflective-field-access", "unwired-code", "write-only-state");

        assertThat(report.findings())
                .extracting(f -> f.rule().name() + ":" + f.key())
                .containsExactlyInAnyOrder(
                        "unwired-code:demo.ReflectiveFields.ChildCounter#trulyUnused",
                        "write-only-state:demo.ReflectiveFields.ChildCounter#setterOnlyVal",
                        "write-only-state:demo.ReflectiveFields.ChildCounter#staticSetterOnlyVal",
                        "write-only-state:demo.ReflectiveFields.ChildCounter#trulyUnread");
    }

    @Test
    void aliasParameterNullChecksRecognizeCallerOwnedMutationsButStillFlagUnmutatedFields(@TempDir Path dir)
            throws IOException {
        var report = TestModels.analyzeFixture(dir, "audit-semantic-structural/alias-null-check", "write-only-state");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.AliasNullCheck#unmutatedObj",
                        "demo.AliasNullCheck#unmutatedMap",
                        "demo.AliasNullCheck#copiedMap");
    }

    @Test
    void recordComponentAccessorsKeepOverriddenInterfaceMethodsLive(@TempDir Path dir) throws IOException {
        var report =
                TestModels.analyzeFixture(dir, "audit-semantic-structural/record-interface-override", "unwired-code");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.RecordOverrides.Named#unusedDefault()");
    }

    @Test
    void singleImplAbstractionSkipsSealedTypesAndCacheLinePaddingHierarchies(@TempDir Path dir) throws IOException {
        var report = TestModels.analyzeFixture(
                dir, "audit-semantic-structural/sealed-and-padding", "single-impl-abstraction");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.SealedAndPadding.SingleInterface", "demo.SealedAndPadding.SingleAbstract");
    }
}

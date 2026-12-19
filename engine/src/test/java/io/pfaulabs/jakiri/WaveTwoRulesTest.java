package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeFixture;
import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.core.Finding;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class WaveTwoRulesTest {

    @Nested
    class SemanticClone {
        @Test
        void flagsAlphaEquivalentCloneAcrossFiles(@TempDir Path dir) throws IOException {
            var r = analyzeFixture(dir, "wave-two/semantic-clone-alpha", "semantic-clone");

            assertThat(r.findings()).hasSize(1).first().satisfies(f -> {
                assertThat(f.key()).startsWith("cart.CartHelper#showTotal");
                assertThat(f.message()).contains("billing.PriceFormatter.formatPrice");
            });
        }

        @Test
        void staysSilentOnDifferentCalleesUnaryDiffAndSmallMethods(@TempDir Path dir) throws IOException {
            var r = analyzeFixture(dir, "wave-two/semantic-clone-silent/Ops.java", "semantic-clone");

            assertThat(r.findings()).isEmpty();
        }
    }

    @Nested
    class PassThroughLayer {
        @Test
        void flagsHollowDelegateClassOverProjectDependency(@TempDir Path dir) throws IOException {
            var r = analyzeFixture(dir, "wave-two/pass-through-layer-delegate", "pass-through-layer");

            assertThat(r.findings())
                    .hasSize(1)
                    .first()
                    .satisfies(f -> assertThat(f.key()).isEqualTo("demo.UserService"));
        }

        @Test
        void staysSilentForInterfaceAdapterExternalWrapperDecoratedAndGenericSpecialization(@TempDir Path dir)
                throws IOException {
            var r = analyzeFixture(dir, "wave-two/pass-through-layer-silent", "pass-through-layer");

            assertThat(r.findings()).isEmpty();
        }
    }

    @Nested
    class UnusedContractMember {
        @Test
        void flagsUnusedInterfaceMemberAndCompletelyUnusedInterface(@TempDir Path dir) throws IOException {
            var r = analyzeFixture(dir, "wave-two/unused-contract-member/App.java", "unused-contract-member");

            assertThat(r.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder("demo.Store#flush()", "demo.Plugin");
        }

        @Test
        void staysSilentWhenCalledViaMethodRefOrExternalSuperInterface(@TempDir Path dir) throws IOException {
            var r = analyzeFixture(dir, "wave-two/unused-contract-member-silent/Clean.java", "unused-contract-member");

            assertThat(r.findings()).isEmpty();
        }
    }

    @Nested
    class StringlyMatchedException {
        @Test
        void flagsCatchMatchingReachableProjectThrowAcrossHops(@TempDir Path dir) throws IOException {
            var r = analyzeFixture(dir, "wave-two/stringly-matched-exception", "stringly-matched-exception");

            assertThat(r.findings()).hasSize(1).first().satisfies(f -> {
                assertThat(f.message()).contains("rate limited", "contains", "SessionClient.checkQuota");
                assertThat(f.evidence()).anyMatch(e -> e.contains("SessionClient.java"));
            });
        }

        @Test
        void staysSilentForExternalErrorsLoggingOnlyAndTests(@TempDir Path dir) throws IOException {
            var r = analyzeFixture(dir, "wave-two/stringly-matched-exception-silent", "stringly-matched-exception");

            assertThat(r.findings()).isEmpty();
        }
    }

    @Nested
    class OverwideVisibility {
        @Test
        void flagsPublicDeclarationsOnlyUsedInSameClassOrSamePackage(@TempDir Path dir) throws IOException {
            var r = analyzeFixture(dir, "wave-two/overwide-visibility", "overwide-visibility");

            assertThat(r.findings())
                    .extracting(Finding.Item::key)
                    .containsExactlyInAnyOrder(
                            "demo.InternalHelper",
                            "demo.InternalHelper#compute(int)",
                            "demo.InternalHelper#scale(int)");
            assertThat(r.findings())
                    .filteredOn(f -> f.key().equals("demo.InternalHelper#scale(int)"))
                    .first()
                    .satisfies(f -> assertThat(f.fix()).contains("`private`"));
            assertThat(r.findings())
                    .filteredOn(f -> f.key().equals("demo.InternalHelper"))
                    .first()
                    .satisfies(f -> assertThat(f.fix()).contains("package-private"));
        }

        @Test
        void staysSilentForPublishedLibraryApi(@TempDir Path dir) throws IOException {
            var r = analyzeFixture(dir, "wave-two/PublicLib.java", true, "overwide-visibility");

            assertThat(r.findings()).isEmpty();
        }

        @Test
        void staysSilentForRecordComponentsAndNestedEnumsChainedAcrossPackages(@TempDir Path dir) throws IOException {
            var r = analyzeFixture(dir, "wave-two/overwide-visibility-records", "overwide-visibility");

            assertThat(r.findings()).isEmpty();
        }
    }
}

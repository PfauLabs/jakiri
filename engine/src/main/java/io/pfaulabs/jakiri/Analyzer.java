package io.pfaulabs.jakiri;

import io.pfaulabs.deslop.jvm.model.LibraryModels;
import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.rules.BlockingInAsyncRule;
import io.pfaulabs.jakiri.rules.ClassCouldBeRecordRule;
import io.pfaulabs.jakiri.rules.FakeImplementationRule;
import io.pfaulabs.jakiri.rules.InertConfigFieldRule;
import io.pfaulabs.jakiri.rules.InjectedMethodsRule;
import io.pfaulabs.jakiri.rules.LombokAccessorRule;
import io.pfaulabs.jakiri.rules.LombokBuilderRule;
import io.pfaulabs.jakiri.rules.LombokConstructorRule;
import io.pfaulabs.jakiri.rules.LombokDataClassRule;
import io.pfaulabs.jakiri.rules.LombokLoggerRule;
import io.pfaulabs.jakiri.rules.LombokStandardMethodsRule;
import io.pfaulabs.jakiri.rules.LombokUtilityClassRule;
import io.pfaulabs.jakiri.rules.LongFileRule;
import io.pfaulabs.jakiri.rules.OverwideContractRule;
import io.pfaulabs.jakiri.rules.OverwideVisibilityRule;
import io.pfaulabs.jakiri.rules.PackageCycleRule;
import io.pfaulabs.jakiri.rules.PassThroughLayerRule;
import io.pfaulabs.jakiri.rules.PassThroughRule;
import io.pfaulabs.jakiri.rules.SingleImplAbstractionRule;
import io.pfaulabs.jakiri.rules.TimeInTestRule;
import io.pfaulabs.jakiri.rules.UnusedContractMemberRule;
import io.pfaulabs.jakiri.rules.UnwiredCodeRule;
import io.pfaulabs.jakiri.rules.WideDirectoryRule;
import io.pfaulabs.jakiri.rules.WriteOnlyStateRule;
import io.pfaulabs.jakiri.rules.bugs.CrossedMappingRule;
import io.pfaulabs.jakiri.rules.bugs.DatePatternRule;
import io.pfaulabs.jakiri.rules.bugs.EndlessRecursionRule;
import io.pfaulabs.jakiri.rules.bugs.ExactClassKeyRule;
import io.pfaulabs.jakiri.rules.bugs.IdentityLookupRule;
import io.pfaulabs.jakiri.rules.bugs.ImmutableModifiedRule;
import io.pfaulabs.jakiri.rules.bugs.ImpossibleConditionRule;
import io.pfaulabs.jakiri.rules.bugs.IncompleteMappingRule;
import io.pfaulabs.jakiri.rules.bugs.InconsistentLockRule;
import io.pfaulabs.jakiri.rules.bugs.LeftoverTempFileRule;
import io.pfaulabs.jakiri.rules.bugs.LockOrderRule;
import io.pfaulabs.jakiri.rules.bugs.LogPlaceholderRule;
import io.pfaulabs.jakiri.rules.bugs.LostUpdateRule;
import io.pfaulabs.jakiri.rules.bugs.ModifiedWhileIteratingRule;
import io.pfaulabs.jakiri.rules.bugs.NeverEqualComparatorRule;
import io.pfaulabs.jakiri.rules.bugs.StaleFlagRule;
import io.pfaulabs.jakiri.rules.bugs.StuckProcessRule;
import io.pfaulabs.jakiri.rules.bugs.UncheckedStatusRule;
import io.pfaulabs.jakiri.rules.bugs.UnclosedResourceRule;
import io.pfaulabs.jakiri.rules.bugs.UninjectedInstanceRule;
import io.pfaulabs.jakiri.rules.bugs.UnprotectedScheduleRule;
import io.pfaulabs.jakiri.rules.bugs.UnroundedDivisionRule;
import io.pfaulabs.jakiri.rules.bugs.UnusedResultRule;
import io.pfaulabs.jakiri.rules.bugs.WrongArgumentCheckedRule;
import io.pfaulabs.jakiri.rules.bugs.WrongDelegateRule;
import io.pfaulabs.jakiri.rules.bugs.data.AfterCommitWriteRule;
import io.pfaulabs.jakiri.rules.bugs.data.CallInTransactionRule;
import io.pfaulabs.jakiri.rules.bugs.data.CascadeToSharedRule;
import io.pfaulabs.jakiri.rules.bugs.data.CommitOnExceptionRule;
import io.pfaulabs.jakiri.rules.bugs.data.EndlessRelationRule;
import io.pfaulabs.jakiri.rules.bugs.data.InMemoryPagingRule;
import io.pfaulabs.jakiri.rules.bugs.data.LazyOutsideTransactionRule;
import io.pfaulabs.jakiri.rules.bugs.data.LoadAllRule;
import io.pfaulabs.jakiri.rules.bugs.data.LockBeforeCommitRule;
import io.pfaulabs.jakiri.rules.bugs.data.QueryInLoopRule;
import io.pfaulabs.jakiri.rules.bugs.data.RacyInsertRule;
import io.pfaulabs.jakiri.rules.bugs.data.ReadOnlyWriteRule;
import io.pfaulabs.jakiri.rules.bugs.data.ReplaceWithoutTransactionRule;
import io.pfaulabs.jakiri.rules.bugs.data.RollbackDespiteCatchRule;
import io.pfaulabs.jakiri.rules.bugs.data.UpdateQueryRule;
import io.pfaulabs.jakiri.rules.bugs.security.DisabledCertificateCheckRule;
import io.pfaulabs.jakiri.rules.bugs.security.EarlyExitComparisonRule;
import io.pfaulabs.jakiri.rules.bugs.security.EndlessTokenRule;
import io.pfaulabs.jakiri.rules.bugs.security.GuessableSecretRule;
import io.pfaulabs.jakiri.rules.bugs.security.HardcodedSecretRule;
import io.pfaulabs.jakiri.rules.bugs.security.LoggedSecretRule;
import io.pfaulabs.jakiri.rules.bugs.security.MissingOwnerCheckRule;
import io.pfaulabs.jakiri.rules.bugs.security.OpenCorsRule;
import io.pfaulabs.jakiri.rules.bugs.security.SecretInResponseRule;
import io.pfaulabs.jakiri.rules.bugs.security.ShadowedSecurityRule;
import io.pfaulabs.jakiri.rules.bugs.security.UnguardedEndpointRule;
import io.pfaulabs.jakiri.rules.bugs.security.UntrustedFormatRule;
import io.pfaulabs.jakiri.rules.bugs.security.UntrustedInputRule;
import io.pfaulabs.jakiri.rules.bugs.security.UnverifiedTokenRule;
import io.pfaulabs.jakiri.rules.bugs.security.WeakPasswordHashRule;
import io.pfaulabs.jakiri.rules.bugs.web.BlockedEventLoopRule;
import io.pfaulabs.jakiri.rules.bugs.web.BlockedSchedulerRule;
import io.pfaulabs.jakiri.rules.bugs.web.CacheKeyRule;
import io.pfaulabs.jakiri.rules.bugs.web.CallUnderLockRule;
import io.pfaulabs.jakiri.rules.bugs.web.GrowingCollectionRule;
import io.pfaulabs.jakiri.rules.bugs.web.LeftoverThreadLocalRule;
import io.pfaulabs.jakiri.rules.bugs.web.LostThreadContextRule;
import io.pfaulabs.jakiri.rules.bugs.web.MissedEvictionRule;
import io.pfaulabs.jakiri.rules.bugs.web.MissingResourceRule;
import io.pfaulabs.jakiri.rules.bugs.web.MissingTimeoutRule;
import io.pfaulabs.jakiri.rules.bugs.web.ModifiedCacheRule;
import io.pfaulabs.jakiri.rules.bugs.web.SharedRequestStateRule;
import io.pfaulabs.jakiri.rules.bugs.web.SharedUnsafeObjectRule;
import io.pfaulabs.jakiri.rules.bugs.web.StaleCacheRule;
import io.pfaulabs.jakiri.rules.bugs.web.UncheckedConstraintRule;
import io.pfaulabs.jakiri.rules.bugs.web.UnheardEventRule;
import io.pfaulabs.jakiri.rules.bugs.web.UnknownConfigKeyRule;
import io.pfaulabs.jakiri.rules.bugs.web.UnknownVariableRule;
import io.pfaulabs.jakiri.rules.bugs.web.UnsubscribedPublisherRule;
import io.pfaulabs.jakiri.rules.clones.RepeatedLogicRule;
import io.pfaulabs.jakiri.rules.clones.SemanticCloneRule;
import io.pfaulabs.jakiri.rules.exceptions.ExceptionCauseErasureRule;
import io.pfaulabs.jakiri.rules.exceptions.SilentExceptionRule;
import io.pfaulabs.jakiri.rules.exceptions.StringlyMatchedExceptionRule;
import io.pfaulabs.jakiri.rules.flow.ConstantParameterRule;
import io.pfaulabs.jakiri.rules.flow.IneffectiveAnnotationRule;
import io.pfaulabs.jakiri.rules.flow.LossyCopyRule;
import io.pfaulabs.jakiri.rules.flow.NeverAssignedFieldRule;
import io.pfaulabs.jakiri.rules.flow.SkippedTestRule;
import io.pfaulabs.jakiri.rules.flow.TestOnlyCodeRule;
import io.pfaulabs.jakiri.rules.flow.TestWithoutSubjectRule;
import io.pfaulabs.jakiri.rules.flow.UnproducedVariantRule;
import io.pfaulabs.jakiri.rules.flow.UnreadPropertyRule;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.Facts.ProgramFacts;
import io.pfaulabs.jakiri.semantic.JavacExtractor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Orchestrates semantic extraction, whole-program indexing, rule evaluation, path exclusions,
/// suppressions, and baseline filtering into a deterministic [Finding.Report].
@UtilityClass
final class Analyzer {
    record AnalysisResult(Program program, Finding.Report report, long extractMs, long analyzeMs) {}

    @FunctionalInterface
    private interface RuleCheck {
        List<Finding.Item> check(Program program, Rules.Rule rule);
    }

    /// Rules that run next to the others, on a thread of their own. They must not use [Program#flow].
    private static final Set<String> SLOW_WITHOUT_FLOW =
            Set.of("repeated-logic", "test-without-subject", "semantic-clone", "overwide-visibility");
    /// What the launcher gives the main thread.
    private static final long RULE_STACK_BYTES = 16L << 20;

    private static final Map<String, RuleCheck> RULE_CHECKS = buildRuleChecks();

    private static Map<String, RuleCheck> buildRuleChecks() {
        var checks = new LinkedHashMap<String, RuleCheck>();
        checks.put("unwired-code", UnwiredCodeRule::check);
        checks.put("test-only-code", TestOnlyCodeRule::check);
        checks.put("unproduced-variant", UnproducedVariantRule::check);
        checks.put("single-impl-abstraction", SingleImplAbstractionRule::check);
        checks.put("pass-through", PassThroughRule::check);
        checks.put("pass-through-layer", PassThroughLayerRule::check);
        checks.put("injected-methods", InjectedMethodsRule::check);
        checks.put("unused-contract-member", UnusedContractMemberRule::check);
        checks.put("overwide-contract", OverwideContractRule::check);
        checks.put("constant-parameter", ConstantParameterRule::check);
        checks.put("semantic-clone", SemanticCloneRule::check);
        checks.put("repeated-logic", RepeatedLogicRule::check);
        checks.put("write-only-state", WriteOnlyStateRule::check);
        checks.put("lossy-copy", LossyCopyRule::check);
        checks.put("never-assigned-field", NeverAssignedFieldRule::check);
        checks.put("unread-property", UnreadPropertyRule::check);
        checks.put("fake-implementation", FakeImplementationRule::check);
        checks.put("ineffective-annotation", IneffectiveAnnotationRule::check);
        checks.put("inert-config-field", InertConfigFieldRule::check);
        checks.put("unprotected-schedule", UnprotectedScheduleRule::check);
        checks.put("immutable-modified", ImmutableModifiedRule::check);
        checks.put("impossible-condition", ImpossibleConditionRule::check);
        checks.put("unused-result", UnusedResultRule::check);
        checks.put("modified-while-iterating", ModifiedWhileIteratingRule::check);
        checks.put("wrong-delegate", WrongDelegateRule::check);
        checks.put("exact-class-key", ExactClassKeyRule::check);
        checks.put("inconsistent-lock", InconsistentLockRule::check);
        checks.put("unclosed-resource", UnclosedResourceRule::check);
        checks.put("lock-order", LockOrderRule::check);
        checks.put("lost-update", LostUpdateRule::check);
        checks.put("stale-flag", StaleFlagRule::check);
        checks.put("log-placeholders", LogPlaceholderRule::check);
        checks.put("wrong-argument-checked", WrongArgumentCheckedRule::check);
        checks.put("incomplete-mapping", IncompleteMappingRule::check);
        checks.put("sql-injection", UntrustedInputRule::sqlInjection);
        checks.put("path-traversal", UntrustedInputRule::pathTraversal);
        checks.put("command-injection", UntrustedInputRule::commandInjection);
        checks.put("request-forgery", UntrustedInputRule::requestForgery);
        checks.put("query-in-loop", QueryInLoopRule::check);
        checks.put("call-in-transaction", CallInTransactionRule::check);
        checks.put("missing-timeout", MissingTimeoutRule::check);
        checks.put("growing-collection", GrowingCollectionRule::check);
        checks.put("commit-on-exception", CommitOnExceptionRule::check);
        checks.put("shared-unsafe-object", SharedUnsafeObjectRule::check);
        checks.put("endless-recursion", EndlessRecursionRule::check);
        checks.put("unrounded-division", UnroundedDivisionRule::check);
        checks.put("identity-lookup", IdentityLookupRule::check);
        checks.put("never-equal-comparator", NeverEqualComparatorRule::check);
        checks.put("uninjected-instance", UninjectedInstanceRule::check);
        checks.put("secret-in-response", SecretInResponseRule::check);
        checks.put("unchecked-constraints", UncheckedConstraintRule::check);
        checks.put("unguarded-endpoint", UnguardedEndpointRule::check);
        checks.put("load-all", LoadAllRule::check);
        checks.put("read-only-write", ReadOnlyWriteRule::check);
        checks.put("incomplete-cache-key", CacheKeyRule::check);
        checks.put("guessable-secret", GuessableSecretRule::check);
        checks.put("logged-secret", LoggedSecretRule::check);
        checks.put("lost-thread-context", LostThreadContextRule::check);
        checks.put("unsubscribed-publisher", UnsubscribedPublisherRule::check);
        checks.put("crossed-mapping", CrossedMappingRule::check);
        checks.put("shadowed-security-rule", ShadowedSecurityRule::check);
        checks.put("open-redirect", UntrustedInputRule::openRedirect);
        checks.put("hardcoded-secret", HardcodedSecretRule::check);
        checks.put("disabled-certificate-check", DisabledCertificateCheckRule::check);
        checks.put("weak-password-hash", WeakPasswordHashRule::check);
        checks.put("write-after-commit", AfterCommitWriteRule::check);
        checks.put("unknown-config-key", UnknownConfigKeyRule::check);
        checks.put("cascade-to-shared", CascadeToSharedRule::check);
        checks.put("call-under-lock", CallUnderLockRule::check);
        checks.put("lazy-outside-transaction", LazyOutsideTransactionRule::check);
        checks.put("blocked-event-loop", BlockedEventLoopRule::check);
        checks.put("lock-before-commit", LockBeforeCommitRule::check);
        checks.put("rollback-despite-catch", RollbackDespiteCatchRule::check);
        checks.put("missing-modifying", UpdateQueryRule::missingModifying);
        checks.put("update-without-transaction", UpdateQueryRule::withoutTransaction);
        checks.put("in-memory-paging", InMemoryPagingRule::check);
        checks.put("modified-cache", ModifiedCacheRule::check);
        checks.put("endless-relation", EndlessRelationRule::check);
        checks.put("leftover-thread-local", LeftoverThreadLocalRule::check);
        checks.put("shared-request-state", SharedRequestStateRule::check);
        checks.put("wrong-date-pattern", DatePatternRule::check);
        checks.put("open-cors", OpenCorsRule::check);
        checks.put("unverified-token", UnverifiedTokenRule::check);
        checks.put("xml-external-entities", UntrustedInputRule::xmlEntities);
        checks.put("unsafe-deserialization", UntrustedInputRule::unsafeDeserialization);
        checks.put("stale-cache", StaleCacheRule::check);
        checks.put("blocked-scheduler", BlockedSchedulerRule::check);
        checks.put("leftover-temp-file", LeftoverTempFileRule::check);
        checks.put("missing-owner-check", MissingOwnerCheckRule::check);
        checks.put("missed-eviction", MissedEvictionRule::check);
        checks.put("unheard-event", UnheardEventRule::check);
        checks.put("unknown-variable", UnknownVariableRule::check);
        checks.put("missing-template", MissingResourceRule::templates);
        checks.put("missing-message", MissingResourceRule::messages);
        checks.put("replace-without-transaction", ReplaceWithoutTransactionRule::check);
        checks.put("racy-insert", RacyInsertRule::check);
        checks.put("stuck-process", StuckProcessRule::check);
        checks.put("unchecked-status", UncheckedStatusRule::check);
        checks.put("early-exit-comparison", EarlyExitComparisonRule::check);
        checks.put("endless-token", EndlessTokenRule::check);
        checks.put("untrusted-format", UntrustedFormatRule::check);
        checks.put("silent-exception", SilentExceptionRule::check);
        checks.put("exception-cause-erasure", ExceptionCauseErasureRule::check);
        checks.put("stringly-matched-exception", StringlyMatchedExceptionRule::check);
        checks.put("blocking-in-async", BlockingInAsyncRule::check);
        checks.put("time-in-test", TimeInTestRule::check);
        checks.put("test-without-subject", TestWithoutSubjectRule::check);
        checks.put("skipped-test", SkippedTestRule::check);
        checks.put("overwide-visibility", OverwideVisibilityRule::check);
        checks.put("package-cycle", PackageCycleRule::check);
        checks.put("long-file", LongFileRule::check);
        checks.put("wide-directory", WideDirectoryRule::check);
        checks.put("class-could-be-record", ClassCouldBeRecordRule::check);
        checks.put("lombok-utility-class", LombokUtilityClassRule::check);
        checks.put("lombok-logger", LombokLoggerRule::check);
        checks.put("lombok-data-class", LombokDataClassRule::check);
        checks.put("lombok-constructor", LombokConstructorRule::check);
        checks.put("lombok-accessor", LombokAccessorRule::check);
        checks.put("lombok-standard-methods", LombokStandardMethodsRule::check);
        checks.put("lombok-builder", LombokBuilderRule::check);
        return Collections.unmodifiableMap(checks);
    }

    static Set<String> registeredRuleNames() {
        return RULE_CHECKS.keySet();
    }

    static AnalysisResult analyze(
            BuildModel model,
            Configuration config,
            Set<String> selectedRules,
            @Nullable Set<String> baselineFingerprints,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles) {
        var models = Config.resolveModels(model.rootDir(), config);
        var extractStart = System.nanoTime();
        var facts = JavacExtractor.extract(model, fileOverrides, deletedFiles, models.semanticModels());
        var extractMs = (System.nanoTime() - extractStart) / 1_000_000L;
        var res = analyzeFacts(facts, models, config, selectedRules, baselineFingerprints);
        return new AnalysisResult(res.program(), res.report(), extractMs, res.analyzeMs());
    }

    /// The fingerprints of what the rules find in `model`, with the configuration of the project at `configRoot`.
    static Set<String> fingerprints(
            BuildModel model, Path configRoot, Configuration config, Set<String> selectedRules) {
        var models = Config.resolveModels(configRoot, config);
        var facts = JavacExtractor.extract(model, Map.of(), Set.of(), models.semanticModels());
        return analyzeFacts(facts, models, config, selectedRules, null).report().findings().stream()
                .map(Finding.Item::fingerprint)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    static AnalysisResult analyzeFacts(
            ProgramFacts facts,
            LibraryModels models,
            Configuration config,
            Set<String> selectedRules,
            @Nullable Set<String> baselineFingerprints) {
        var analyzeStart = System.nanoTime();
        var program = Program.build(facts, models);
        var raw = runRules(program, selectedRules);

        var isExcluded = Config.pathExcluder(config);
        var inScope = new ArrayList<Finding.Item>(raw.size());
        for (var f : raw) {
            if (!isExcluded.test(f.pos().file())) {
                inScope.add(f);
            }
        }

        var sup = Suppressions.apply(program, isExcluded, selectedRules, inScope);

        var active = new ArrayList<Finding.Item>();
        var baselined = 0;
        for (var f : sup.active()) {
            if (baselineFingerprints != null && baselineFingerprints.contains(f.fingerprint())) {
                baselined++;
            } else {
                active.add(f);
            }
        }

        active.sort(Comparator.comparing(Finding.Item::pos, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(f -> f.rule().name())
                .thenComparing(Finding.Item::key)
                .thenComparing(Finding.Item::message));

        var notes = new ArrayList<>(sup.notes());
        for (var modelNote : facts.notes()) {
            notes.add(new Finding.Note(modelNote, null));
        }

        return new AnalysisResult(
                program,
                new Finding.Report(active, notes, sup.suppressedCount(), baselined, 0, null),
                0,
                (System.nanoTime() - analyzeStart) / 1_000_000L);
    }

    private static List<Finding.Item> runRules(Program program, Set<String> selectedRules) {
        var aside = CompletableFuture.supplyAsync(
                () -> runRules(program, selectedRules, SLOW_WITHOUT_FLOW::contains), task -> {
                    var thread = new Thread(null, task, "jakiri-rules", RULE_STACK_BYTES);
                    thread.setDaemon(true);
                    thread.start();
                });
        var found = runRules(program, selectedRules, name -> !SLOW_WITHOUT_FLOW.contains(name));
        try {
            found.putAll(aside.join());
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            if (e.getCause() instanceof Error cause) {
                throw cause;
            }
            throw e;
        }
        return Rules.ALL.stream()
                .flatMap(rule -> found.getOrDefault(rule.name(), List.of()).stream())
                .toList();
    }

    private static Map<String, List<Finding.Item>> runRules(
            Program program, Set<String> selectedRules, Predicate<String> isMine) {
        var found = new TreeMap<String, List<Finding.Item>>();
        for (var rule : Rules.ALL) {
            if (selectedRules.contains(rule.name()) && isMine.test(rule.name())) {
                found.put(rule.name(), runRule(rule, program));
            }
        }
        return found;
    }

    private static List<Finding.Item> runRule(Rules.Rule rule, Program program) {
        var check = RULE_CHECKS.get(rule.name());
        if (check == null) {
            throw new ToolError("unknown rule `" + rule.name() + "`");
        }
        return check.check(program, rule);
    }
}

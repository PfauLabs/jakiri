package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.LibraryModels;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.core.ToolError;
import io.pfaulabs.jakiri.rules.*;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.Facts.ProgramFacts;
import io.pfaulabs.jakiri.semantic.JavacExtractor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.experimental.UtilityClass;

/**
 * Orchestrates semantic extraction, whole-program indexing, rule evaluation, path exclusions,
 * suppressions, and baseline filtering into a deterministic {@link Finding.Report}.
 */
@UtilityClass
public final class Analyzer {
    public record AnalysisResult(Program program, Finding.Report report) {}

    public static AnalysisResult analyze(
            BuildModel model,
            Configuration config,
            Set<String> selectedRules,
            Set<String> baselineFingerprints,
            Map<Path, String> fileOverrides,
            Set<Path> deletedFiles
    ) {
        var models = LibraryModels.resolve(model.rootDir(), config);
        var facts = JavacExtractor.extract(model, fileOverrides, deletedFiles, models.semanticModels());
        return analyzeFacts(facts, models, config, selectedRules, baselineFingerprints);
    }

    public static AnalysisResult analyzeFacts(
            ProgramFacts facts,
            Configuration config,
            Set<String> selectedRules,
            Set<String> baselineFingerprints
    ) {
        return analyzeFacts(facts, LibraryModels.resolve(null, config), config, selectedRules, baselineFingerprints);
    }

    public static AnalysisResult analyzeFacts(
            ProgramFacts facts,
            LibraryModels models,
            Configuration config,
            Set<String> selectedRules,
            Set<String> baselineFingerprints
    ) {
        var program = Program.build(facts, models);
        var raw = new ArrayList<Finding.Item>();
        for (var rule : Rules.ALL) {
            if (selectedRules.contains(rule.name())) {
                raw.addAll(runRule(rule.name(), program));
            }
        }

        var isExcluded = Config.pathExcluder(config);
        var inScope = new ArrayList<Finding.Item>(raw.size());
        for (var f : raw) {
            if (f.pos() == null || !isExcluded.test(f.pos().file())) {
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

        active.sort(Comparator
                .comparing(Finding.Item::pos, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(f -> f.rule().name())
                .thenComparing(Finding.Item::key)
                .thenComparing(Finding.Item::message));

        var notes = new ArrayList<>(sup.notes());
        for (var modelNote : facts.notes()) {
            notes.add(new Finding.Note(modelNote, null));
        }

        return new AnalysisResult(program, new Finding.Report(active, notes, sup.suppressedCount(), baselined));
    }

    private static List<Finding.Item> runRule(String ruleName, Program program) {
        return switch (ruleName) {
            case "unwired-code" -> UnwiredCodeRule.check(program);
            case "single-impl-abstraction" -> SingleImplAbstractionRule.check(program);
            case "pass-through" -> PassThroughRule.check(program);
            case "pass-through-layer" -> PassThroughLayerRule.check(program);
            case "unused-contract-member" -> UnusedContractMemberRule.check(program);
            case "overwide-contract" -> OverwideContractRule.check(program);
            case "semantic-clone" -> SemanticCloneRule.check(program);
            case "write-only-state" -> WriteOnlyStateRule.check(program);
            case "fake-implementation" -> FakeImplementationRule.check(program);
            case "inert-config-field" -> InertConfigFieldRule.check(program);
            case "silent-exception" -> SilentExceptionRule.check(program);
            case "exception-cause-erasure" -> ExceptionCauseErasureRule.check(program);
            case "stringly-matched-exception" -> StringlyMatchedExceptionRule.check(program);
            case "blocking-in-async" -> BlockingInAsyncRule.check(program);
            case "time-in-test" -> TimeInTestRule.check(program);
            case "overwide-visibility" -> OverwideVisibilityRule.check(program);
            case "package-cycle" -> PackageCycleRule.check(program);
            case "long-file" -> LongFileRule.check(program);
            case "wide-directory" -> WideDirectoryRule.check(program);
            case "class-could-be-record" -> ClassCouldBeRecordRule.check(program);
            case "lombok-utility-class" -> LombokUtilityClassRule.check(program);
            case "lombok-logger" -> LombokLoggerRule.check(program);
            case "lombok-data-class" -> LombokDataClassRule.check(program);
            case "lombok-constructor" -> LombokConstructorRule.check(program);
            case "lombok-accessor" -> LombokAccessorRule.check(program);
            case "lombok-standard-methods" -> LombokStandardMethodsRule.check(program);
            case "lombok-builder" -> LombokBuilderRule.check(program);
            default -> throw new ToolError("unknown rule `" + ruleName + "`");
        };
    }
}

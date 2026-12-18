package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.BoilerplateTier;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.Facts.AccessorFact;
import io.pfaulabs.jakiri.semantic.Facts.AccessorStyle;
import io.pfaulabs.jakiri.semantic.Facts.ClassStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.CtorStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.FieldStructureFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import lombok.experimental.UtilityClass;

/**
 * Shared eligibility, non-overlapping priority predicates, and live-class iteration helpers for
 * {@code class-could-be-record} and the {@code lombok-*} rules.
 */
@UtilityClass
final class BoilerplateRulesSupport {
    private static final Set<String> THROWABLE_ROOTS =
            Set.of("java.lang.Throwable", "java.lang.Exception", "java.lang.RuntimeException", "java.lang.Error");

    private static final Set<String> RECORD_DISQUALIFYING_LOMBOK = Set.of("Value", "Data", "Builder", "SuperBuilder");
    private static final Set<String> DATA_OR_VALUE = Set.of("Data", "Value");
    private static final Set<String> FORBIDDEN_RECORD_COMPONENT_NAMES =
            Set.of("clone", "finalize", "getClass", "hashCode", "notify", "notifyAll", "toString", "wait");
    static final Set<String> LOMBOK_LOGGER_ANNOTATIONS =
            Set.of("Slf4j", "Log4j2", "Log", "CommonsLog", "JBossLog", "CustomLog", "Flogger", "XSlf4j");

    static void forEachLiveClass(
            Program program, boolean requireLombok, BiConsumer<DeclEntry, ClassStructureFact> consumer) {
        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.CLASS || !program.isLive(d.key())) continue;
            if (requireLombok && !entry.unit().hasLombok()) continue;
            var cs = program.classStructuresByKey.get(d.key());
            if (cs != null) {
                consumer.accept(entry, cs);
            }
        }
    }

    static boolean isJpaEntity(Program program, DeclFact d) {
        return program.hasMatchingAnnotation(d, program.models.boilerplate().entityAnnotations());
    }

    static boolean isThrowableSubclass(Program program, DeclFact d) {
        return program.supertypeClosure(d.key()).stream().anyMatch(THROWABLE_ROOTS::contains);
    }

    static BoilerplateTier tier(Program program, DeclEntry entry, ClassStructureFact cs) {
        return program.boilerplateTier(entry.decl().key(), () -> classifyTier(program, entry, cs));
    }

    private static BoilerplateTier classifyTier(Program program, DeclEntry entry, ClassStructureFact cs) {
        if (isRecordCandidate(program, entry, cs)) {
            return BoilerplateTier.RECORD;
        }
        if (isUtilityClassCandidate(program, entry, cs)) {
            return BoilerplateTier.UTILITY;
        }
        return classifyDataClassUnchecked(program, entry, cs);
    }

    private static boolean isRecordCandidate(Program program, DeclEntry entry, ClassStructureFact cs) {
        var d = entry.decl();
        if (entry.unit().effectiveLanguageLevel() < 16
                || cs.isInnerNonStatic()
                || cs.isSealed()
                || !cs.extendsObject()
                || hasSubclasses(program, d)
                || cs.instanceFields().isEmpty()
                || cs.hasSpecialJvmSemantics()
                || cs.hasAnyLombok(RECORD_DISQUALIFYING_LOMBOK)
                || isFrameworkBeanOrEntity(program, d)
                || hasResourceOrConcurrencyField(program, cs)) {
            return false;
        }
        return areFieldsRecordEligible(program, d, cs)
                && hasRecordCompatibleConstructors(d, cs)
                && areFieldsExposedForRecord(program, entry, cs);
    }

    private static boolean isUtilityClassCandidate(Program program, DeclEntry entry, ClassStructureFact cs) {
        if (!entry.unit().hasLombok()) return false;
        var d = entry.decl();
        if (cs.isInnerNonStatic()
                || !cs.extendsObject()
                || !d.supertypes().isEmpty()
                || cs.hasLombok("UtilityClass")
                || hasMainMethod(program, d)
                || cs.hasInstanceInitializerBlock()
                || isFrameworkBeanOrEntity(program, d)
                || cs.staticFieldCount() + cs.staticMethodCount() == 0
                || !cs.instanceFields().isEmpty()
                || cs.instanceMethodCount() > 0
                || hasSubclasses(program, d)) {
            return false;
        }
        if (cs.constructors().size() == 1) {
            var ctor = cs.constructors().getFirst();
            return ctor.visibility() == Visibility.PRIVATE
                    && ctor.paramCount() == 0
                    && !ctor.hasAnnotations()
                    && (ctor.isEmptyBody() || ctor.isUnsupportedThrowOnly());
        }
        return cs.constructors().isEmpty() && d.isFinal() && !program.isInstantiated(d.fqName());
    }

    static String accessLevelSuffix(Visibility vis) {
        return switch (vis) {
            case PUBLIC -> "";
            case PACKAGE -> "(access = AccessLevel.PACKAGE)";
            case PROTECTED -> "(access = AccessLevel.PROTECTED)";
            case PRIVATE -> "(access = AccessLevel.PRIVATE)";
        };
    }

    static String accessLevelValueSuffix(Visibility vis) {
        return switch (vis) {
            case PUBLIC -> "";
            case PACKAGE -> "(AccessLevel.PACKAGE)";
            case PROTECTED -> "(AccessLevel.PROTECTED)";
            case PRIVATE -> "(AccessLevel.PRIVATE)";
        };
    }

    static String accessorStyleNote(List<AccessorFact> accessors) {
        if (accessors.isEmpty()) return "";
        var allFluent = true;
        var hasChainedSetter = false;
        var allSettersChained = true;
        for (var a : accessors) {
            if (!a.style().isFluent()) allFluent = false;
            if (!a.isGetter()) {
                if (a.style() == AccessorStyle.CHAINED_SET) hasChainedSetter = true;
                else allSettersChained = false;
            }
        }
        if (allFluent) return " with `@Accessors(fluent = true)`";
        if (hasChainedSetter && allSettersChained) return " with `@Accessors(chain = true)`";
        return "";
    }

    private static BoilerplateTier classifyDataClassUnchecked(Program program, DeclEntry entry, ClassStructureFact cs) {
        var d = entry.decl();
        if (!entry.unit().hasLombok()
                || cs.isInnerNonStatic()
                || cs.isSealed()
                || cs.hasAnyLombok(DATA_OR_VALUE)
                || cs.instanceFields().isEmpty()
                || cs.hasSpecialJvmSemantics()
                || isFrameworkBeanOrEntity(program, d)
                || hasResourceOrConcurrencyField(program, cs)) {
            return BoilerplateTier.NONE;
        }
        var getters = validAccessorsByField(cs, true);
        var nonFinalCount = countNonFinalFields(cs);
        if (nonFinalCount == 0) {
            return isValueCandidate(program, d, cs, getters) ? BoilerplateTier.VALUE : BoilerplateTier.NONE;
        }
        return isDataCandidate(program, d, cs, getters, nonFinalCount) ? BoilerplateTier.DATA : BoilerplateTier.NONE;
    }

    private static boolean isValueCandidate(
            Program program, DeclFact d, ClassStructureFact cs, Map<String, AccessorFact> getters) {
        if (hasSubclasses(program, d)) return false;
        if (cs.instanceFields().size() < 2 && !cs.hasAnyBoilerplateObjectMethod()) return false;
        var covering = new ArrayList<AccessorFact>(cs.instanceFields().size());
        for (var f : cs.instanceFields()) {
            var g = getters.get(f.name());
            if (f.isVolatile()
                    || f.isTransient()
                    || f.hasInitializer()
                    || hasCollectionMutation(program, f)
                    || g == null
                    || g.visibility() != Visibility.PUBLIC) {
                return false;
            }
            covering.add(g);
        }
        return hasUniformStyle(covering) && hasMatchingPureAllArgsCtor(cs);
    }

    private static boolean isDataCandidate(
            Program program, DeclFact d, ClassStructureFact cs, Map<String, AccessorFact> getters, int nonFinalCount) {
        if ((hasHandWrittenObjectMethod(program, d, "equals") && !cs.hasBoilerplateEquals())
                || (hasHandWrittenObjectMethod(program, d, "hashCode") && !cs.hasBoilerplateHashCode())) {
            return false;
        }
        for (var c : cs.constructors()) {
            if (!isDataCompatibleConstructor(c)) {
                return false;
            }
        }
        var setters = validAccessorsByField(cs, false);
        var covering = new ArrayList<AccessorFact>(cs.instanceFields().size() + nonFinalCount);
        var coveredGetters = 0;
        var coveredSetters = 0;
        for (var f : cs.instanceFields()) {
            if (f.isVolatile() || f.isTransient()) return false;
            var g = getters.get(f.name());
            if (g != null && g.visibility() == Visibility.PUBLIC) {
                coveredGetters++;
                covering.add(g);
            }
            if (!f.isFinal()) {
                var s = setters.get(f.name());
                if (s != null && s.visibility() == Visibility.PUBLIC) {
                    coveredSetters++;
                    covering.add(s);
                }
            }
        }
        return coveredGetters == cs.instanceFields().size()
                && coveredSetters == nonFinalCount
                && hasUniformStyle(covering);
    }

    private static boolean areFieldsRecordEligible(Program program, DeclFact d, ClassStructureFact cs) {
        var hasArrayField = false;
        for (var f : cs.instanceFields()) {
            if (!f.isFinal() || f.isVolatile() || f.isTransient() || f.hasInitializer()) return false;
            if (FORBIDDEN_RECORD_COMPONENT_NAMES.contains(f.name())) return false;
            if (hasCollectionMutation(program, f)) return false;
            if (f.typeFq().endsWith("[]")) hasArrayField = true;
        }
        // Records compare array components by reference (==), not Arrays.equals
        return !hasArrayField || (!cs.hasBoilerplateEquals() && !hasHandWrittenObjectMethod(program, d, "equals"));
    }

    private static boolean hasRecordCompatibleConstructors(DeclFact d, ClassStructureFact cs) {
        if (cs.constructors().isEmpty()) return false;
        CtorStructureFact canonical = null;
        for (var c : cs.constructors()) {
            if (!c.isUnannotated()) return false;
            if (c.recordCompatibleCanonical()) canonical = c;
            else if (!c.recordCompatibleDelegating()) return false;
        }
        return canonical != null
                && Program.visibilityRank(canonical.visibility()) >= Program.visibilityRank(d.visibility());
    }

    private static boolean areFieldsExposedForRecord(Program program, DeclEntry entry, ClassStructureFact cs) {
        var gettersByField = validAccessorsByField(cs, true);
        var usesBeanGetter = false;
        var hasPublicField = false;
        for (var f : cs.instanceFields()) {
            if (f.visibility() == Visibility.PUBLIC) {
                hasPublicField = true;
            }
            var getter = gettersByField.get(f.name());
            if (getter == null && f.visibility() != Visibility.PUBLIC) return false;
            if (getter != null && getter.style().isStandardBeanGetter() && !hasFluentGetterForField(cs, f.name())) {
                usesBeanGetter = true;
            }
        }
        // Public API safety: never suggest renaming getX()/isX() to x() or hiding public final fields on published
        // library APIs
        return !program.isExternalApi(entry) || (!usesBeanGetter && !hasPublicField);
    }

    private static boolean isFrameworkBeanOrEntity(Program program, DeclFact d) {
        var bp = program.models.boilerplate();
        if (program.isConfigClass(d) || isJpaEntity(program, d)) return true;
        if (program.hasMatchingAnnotation(d, bp.beanAnnotations())) return true;
        var fieldDi = bp.fieldDiAnnotations();
        if (fieldDi.isEmpty()) return false;
        for (var member : program.declsByOwner.getOrDefault(d.key(), List.of())) {
            var md = member.decl();
            if (md.kind() == DeclKind.FIELD && !md.isStatic() && program.hasMatchingAnnotation(md, fieldDi)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasResourceOrConcurrencyField(Program program, ClassStructureFact cs) {
        var resources = program.models.boilerplate().resourceTypes();
        for (var f : cs.instanceFields()) {
            if (resources.matches(f.typeFq())) {
                return true;
            }
            for (var sup : program.supertypeClosure(f.typeFq())) {
                if (resources.matches(sup)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasCollectionMutation(Program program, FieldStructureFact field) {
        return program.refsByTarget.getOrDefault(field.key(), List.of()).stream()
                .anyMatch(r -> r.kind() == RefKind.MUTATE_COLLECTION);
    }

    private static boolean hasSubclasses(Program program, DeclFact d) {
        return !program.implementorsBySuperFq.getOrDefault(d.fqName(), Set.of()).isEmpty();
    }

    private static int countNonFinalFields(ClassStructureFact cs) {
        var count = 0;
        for (var f : cs.instanceFields()) {
            if (!f.isFinal()) count++;
        }
        return count;
    }

    private static boolean hasUniformStyle(List<AccessorFact> accessors) {
        if (accessors.isEmpty()) return false;
        var anyFluent = false;
        var anyStandard = false;
        var anyChained = false;
        var anyPlainSetter = false;
        for (var a : accessors) {
            if (a.style().isFluent()) anyFluent = true;
            else anyStandard = true;
            if (a.style() == AccessorStyle.CHAINED_SET) anyChained = true;
            else if (a.style() == AccessorStyle.STANDARD_SET) anyPlainSetter = true;
        }
        return !(anyFluent && anyStandard) && !(anyChained && anyPlainSetter);
    }

    private static Map<String, AccessorFact> validAccessorsByField(ClassStructureFact cs, boolean getters) {
        var map = new HashMap<String, AccessorFact>();
        for (var a : cs.accessors()) {
            if (a.isGetter() == getters && a.isEligibleForLombok()) {
                map.putIfAbsent(a.fieldName(), a);
            }
        }
        return map;
    }

    private static boolean hasMainMethod(Program program, DeclFact owner) {
        return program.declsByOwner.getOrDefault(owner.key(), List.of()).stream()
                .map(DeclEntry::decl)
                .anyMatch(md -> md.kind() == DeclKind.METHOD
                        && md.body() != null
                        && md.body().isMainMethod());
    }

    static boolean hasFluentGetterForField(ClassStructureFact cs, String fieldName) {
        return cs.accessors().stream()
                .anyMatch(a -> a.style() == AccessorStyle.FLUENT_GET
                        && a.fieldName().equals(fieldName)
                        && a.isEligibleForLombok());
    }

    private static boolean hasMatchingPureAllArgsCtor(ClassStructureFact cs) {
        return cs.constructors().stream()
                .anyMatch(c -> c.visibility() == Visibility.PUBLIC
                        && c.isPureFieldAssignment()
                        && c.assignsAllLombokFieldsInOrder()
                        && c.isUnannotated());
    }

    private static boolean isDataCompatibleConstructor(CtorStructureFact c) {
        if (!c.isUnannotated() || c.visibility() != Visibility.PUBLIC || c.callsSuperWithArgs() || c.callsThis()) {
            return false;
        }
        return (c.paramCount() == 0 && c.isEmptyBody())
                || (c.isPureFieldAssignment() && c.assignsAllRequiredFieldsInOrder());
    }

    private static boolean hasHandWrittenObjectMethod(Program program, DeclFact owner, String name) {
        return program.declsByOwner.getOrDefault(owner.key(), List.of()).stream()
                .map(DeclEntry::decl)
                .anyMatch(md -> !md.isSynthetic() && md.name().equals(name) && Program.isStandardObjectMethod(md));
    }
}

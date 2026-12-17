package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.Facts.*;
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
    enum DataClassKind {
        NONE,
        VALUE,
        DATA
    }

    private static final Set<String> JPA_ANNOTATIONS = Set.of(
            "jakarta.persistence.Entity", "javax.persistence.Entity",
            "jakarta.persistence.MappedSuperclass", "javax.persistence.MappedSuperclass",
            "jakarta.persistence.Embeddable", "javax.persistence.Embeddable",
            "jakarta.persistence.Table", "javax.persistence.Table",
            "org.springframework.data.mongodb.core.mapping.Document",
            "org.springframework.data.neo4j.core.schema.Node",
            "org.springframework.data.redis.core.RedisHash",
            "software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean"
    );

    private static final Set<String> FRAMEWORK_CLASS_ANNOTATIONS = Set.of(
            "org.springframework.stereotype.Component", "org.springframework.stereotype.Service",
            "org.springframework.stereotype.Repository", "org.springframework.stereotype.Controller",
            "org.springframework.web.bind.annotation.RestController",
            "org.springframework.context.annotation.Configuration",
            "org.springframework.boot.autoconfigure.SpringBootApplication",
            "org.springframework.boot.context.properties.ConfigurationProperties",
            "jakarta.inject.Singleton", "javax.inject.Singleton",
            "jakarta.enterprise.context.ApplicationScoped", "javax.enterprise.context.ApplicationScoped",
            "jakarta.enterprise.context.RequestScoped", "javax.enterprise.context.RequestScoped",
            "jakarta.enterprise.context.SessionScoped", "javax.enterprise.context.SessionScoped",
            "jakarta.enterprise.context.Dependent", "javax.enterprise.context.Dependent",
            "jakarta.inject.Named", "javax.inject.Named",
            "io.micronaut.http.annotation.Controller", "io.micronaut.context.annotation.Bean",
            "io.micronaut.context.annotation.Factory",
            "io.micronaut.context.annotation.ConfigurationProperties",
            "io.quarkus.runtime.annotations.ConfigRoot",
            "com.google.auto.value.AutoValue", "org.immutables.value.Value.Immutable",
            "dagger.Module", "dagger.Component"
    );

    private static final Set<String> FIELD_DI_ANNOTATIONS = Set.of(
            "javax.inject.Inject", "jakarta.inject.Inject",
            "org.springframework.beans.factory.annotation.Autowired",
            "javax.persistence.PersistenceContext", "jakarta.persistence.PersistenceContext",
            "javax.annotation.Resource", "jakarta.annotation.Resource",
            "org.springframework.beans.factory.annotation.Value",
            "io.micronaut.context.annotation.Value",
            "org.eclipse.microprofile.config.inject.ConfigProperty"
    );

    private static final Set<String> RESOURCE_OR_CONCURRENCY_TYPES = Set.of(
            "java.util.concurrent.Semaphore", "java.util.concurrent.CountDownLatch",
            "java.util.concurrent.CyclicBarrier", "java.util.concurrent.Phaser",
            "java.util.concurrent.Exchanger", "java.util.concurrent.Executor",
            "java.util.concurrent.ExecutorService", "java.util.concurrent.ScheduledExecutorService",
            "java.util.concurrent.ThreadPoolExecutor", "java.util.concurrent.ForkJoinPool",
            "java.util.concurrent.BlockingQueue", "java.util.concurrent.ArrayBlockingQueue",
            "java.util.concurrent.LinkedBlockingQueue", "java.util.concurrent.ConcurrentHashMap",
            "java.util.concurrent.CompletableFuture", "java.util.concurrent.Future",
            "java.lang.Thread", "java.lang.ThreadLocal", "java.lang.AutoCloseable", "java.io.Closeable",
            "java.io.InputStream", "java.io.OutputStream", "java.io.Reader", "java.io.Writer",
            "java.io.PrintStream", "java.io.PrintWriter", "java.io.RandomAccessFile",
            "java.net.Socket", "java.net.ServerSocket", "java.net.http.HttpClient",
            "java.util.Random", "java.security.SecureRandom",
            "org.slf4j.Logger", "org.apache.logging.log4j.Logger", "java.util.logging.Logger",
            "org.apache.commons.logging.Log", "org.jboss.logging.Logger"
    );

    private static final Set<String> THROWABLE_ROOTS = Set.of(
            "java.lang.Throwable", "java.lang.Exception", "java.lang.RuntimeException", "java.lang.Error"
    );

    private static final Set<String> RECORD_DISQUALIFYING_LOMBOK = Set.of("Value", "Data", "Builder", "SuperBuilder");
    private static final Set<String> DATA_OR_VALUE = Set.of("Data", "Value");
    static final Set<String> LOMBOK_LOGGER_ANNOTATIONS = Set.of(
            "Slf4j", "Log4j2", "Log", "CommonsLog", "JBossLog", "CustomLog", "Flogger", "XSlf4j"
    );

    static void forEachLiveClass(
            Program program,
            boolean requireLombok,
            BiConsumer<DeclEntry, ClassStructureFact> consumer
    ) {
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

    static boolean isJpaEntity(DeclFact d) {
        return d.annotations().stream().anyMatch(a -> JPA_ANNOTATIONS.contains(a.fqName()));
    }

    static boolean isThrowableSubclass(Program program, DeclFact d) {
        return program.supertypeClosure(d.key()).stream().anyMatch(THROWABLE_ROOTS::contains);
    }

    static boolean isRecordCandidate(Program program, DeclEntry entry, ClassStructureFact cs) {
        var d = entry.decl();
        if (entry.unit().effectiveLanguageLevel() < 16
                || cs.isInnerNonStatic() || cs.isSealed()
                || !cs.extendsObject() || hasSubclasses(program, d)
                || cs.instanceFields().isEmpty()
                || cs.hasSpecialJvmSemantics()
                || cs.hasAnyLombok(RECORD_DISQUALIFYING_LOMBOK)
                || isFrameworkBeanOrEntity(d, cs)
                || hasResourceOrConcurrencyField(cs)) {
            return false;
        }
        return areFieldsRecordEligible(program, d, cs)
                && hasRecordCompatibleConstructors(d, cs)
                && areFieldsExposedForRecord(program, entry, cs);
    }

    static boolean isUtilityClassCandidate(Program program, DeclEntry entry, ClassStructureFact cs) {
        if (!entry.unit().hasLombok()) return false;
        var d = entry.decl();
        if (cs.isInnerNonStatic() || !cs.extendsObject() || !d.supertypes().isEmpty()
                || cs.hasLombok("UtilityClass") || hasMainMethod(program, d)
                || cs.hasInstanceInitializerBlock() || isFrameworkBeanOrEntity(d, cs)
                || cs.staticFieldCount() + cs.staticMethodCount() == 0
                || !cs.instanceFields().isEmpty() || cs.instanceMethodCount() > 0
                || hasSubclasses(program, d)) {
            return false;
        }
        if (cs.constructors().size() == 1) {
            var ctor = cs.constructors().get(0);
            return ctor.visibility() == Visibility.PRIVATE
                    && ctor.paramCount() == 0
                    && !ctor.hasAnnotations()
                    && (ctor.isEmptyBody() || ctor.isUnsupportedThrowOnly());
        }
        return cs.constructors().isEmpty()
                && d.isFinal()
                && !program.instantiatedTypeFqNames.contains(d.fqName());
    }

    static boolean isHandledByHigherPriorityRule(Program program, DeclEntry entry, ClassStructureFact cs) {
        return isRecordCandidate(program, entry, cs)
                || isUtilityClassCandidate(program, entry, cs)
                || classifyDataClassUnchecked(program, entry, cs) != DataClassKind.NONE;
    }

    static DataClassKind classifyDataClass(Program program, DeclEntry entry, ClassStructureFact cs) {
        return isRecordCandidate(program, entry, cs)
                ? DataClassKind.NONE
                : classifyDataClassUnchecked(program, entry, cs);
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

    private static DataClassKind classifyDataClassUnchecked(Program program, DeclEntry entry, ClassStructureFact cs) {
        var d = entry.decl();
        if (!entry.unit().hasLombok() || cs.isInnerNonStatic() || cs.isSealed()
                || cs.hasAnyLombok(DATA_OR_VALUE) || cs.instanceFields().isEmpty()
                || cs.hasSpecialJvmSemantics()
                || isFrameworkBeanOrEntity(d, cs) || hasResourceOrConcurrencyField(cs)) {
            return DataClassKind.NONE;
        }
        var getters = validAccessorsByField(cs, true);
        var nonFinalCount = countNonFinalFields(cs);
        if (nonFinalCount == 0) {
            return isValueCandidate(program, d, cs, getters) ? DataClassKind.VALUE : DataClassKind.NONE;
        }
        return isDataCandidate(cs, getters, nonFinalCount) ? DataClassKind.DATA : DataClassKind.NONE;
    }

    private static boolean isValueCandidate(
            Program program, DeclFact d, ClassStructureFact cs, Map<String, AccessorFact> getters
    ) {
        if (hasSubclasses(program, d)) return false;
        if (cs.instanceFields().size() < 2 && !cs.hasAnyBoilerplateObjectMethod()) return false;
        var covering = new ArrayList<AccessorFact>(cs.instanceFields().size());
        for (var f : cs.instanceFields()) {
            var g = getters.get(f.name());
            if (f.isVolatile() || f.isTransient() || f.hasInitializer()
                    || hasCollectionMutation(program, f)
                    || g == null || g.visibility() != Visibility.PUBLIC) {
                return false;
            }
            covering.add(g);
        }
        return hasUniformStyle(covering) && hasMatchingPureAllArgsCtor(cs);
    }

    private static boolean isDataCandidate(
            ClassStructureFact cs, Map<String, AccessorFact> getters, int nonFinalCount
    ) {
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
            if (hasCollectionMutation(program, f)) return false;
            if (f.typeFq().endsWith("[]")) hasArrayField = true;
        }
        // Records compare array components by reference (==), not Arrays.equals
        return !hasArrayField || (!cs.hasBoilerplateEquals() && !hasHandWrittenEquals(program, d));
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
        for (var f : cs.instanceFields()) {
            var getter = gettersByField.get(f.name());
            if (getter == null && f.visibility() != Visibility.PUBLIC) return false;
            if (getter != null && getter.style().isStandardBeanGetter() && !hasFluentGetterForField(cs, f.name())) {
                usesBeanGetter = true;
            }
        }
        // Public API safety: never suggest renaming getX()/isX() to x() on published library APIs
        return !program.isExternalApi(entry) || !usesBeanGetter;
    }

    private static boolean isFrameworkBeanOrEntity(DeclFact d, ClassStructureFact cs) {
        if (d.isConfigClass() || isJpaEntity(d)) return true;
        if (d.annotations().stream().anyMatch(a -> FRAMEWORK_CLASS_ANNOTATIONS.contains(a.fqName()))) return true;
        return cs.instanceFields().stream()
                .anyMatch(f -> f.otherAnnotations().stream().anyMatch(FIELD_DI_ANNOTATIONS::contains));
    }

    private static boolean hasResourceOrConcurrencyField(ClassStructureFact cs) {
        return cs.instanceFields().stream().anyMatch(f -> isResourceOrConcurrencyType(f.typeFq()));
    }

    private static boolean isResourceOrConcurrencyType(String typeFq) {
        if (typeFq == null || typeFq.isEmpty()) return false;
        return RESOURCE_OR_CONCURRENCY_TYPES.contains(typeFq)
                || typeFq.startsWith("java.util.concurrent.locks.")
                || typeFq.startsWith("java.util.concurrent.atomic.")
                || typeFq.startsWith("java.nio.channels.")
                || typeFq.startsWith("java.sql.")
                || typeFq.startsWith("javax.sql.");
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
                .anyMatch(md -> md.kind() == DeclKind.METHOD && md.body() != null && md.body().isMainMethod());
    }

    private static boolean hasFluentGetterForField(ClassStructureFact cs, String fieldName) {
        return cs.accessors().stream()
                .anyMatch(a -> a.style() == AccessorStyle.FLUENT_GET
                        && a.fieldName().equals(fieldName)
                        && a.isEligibleForLombok());
    }

    private static boolean hasMatchingPureAllArgsCtor(ClassStructureFact cs) {
        return cs.constructors().stream()
                .anyMatch(c -> c.isPureFieldAssignment() && c.assignsAllLombokFieldsInOrder() && c.isUnannotated());
    }

    private static boolean hasHandWrittenEquals(Program program, DeclFact owner) {
        return program.declsByOwner.getOrDefault(owner.key(), List.of()).stream()
                .map(DeclEntry::decl)
                .anyMatch(md -> md.kind() == DeclKind.METHOD && !md.isSynthetic() && md.name().equals("equals")
                        && md.params().size() == 1 && md.params().get(0).type().fqName().equals("java.lang.Object"));
    }
}

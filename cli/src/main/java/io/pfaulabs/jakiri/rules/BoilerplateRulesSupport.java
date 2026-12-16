package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.Facts.*;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.experimental.UtilityClass;

/**
 * Shared eligibility and non-overlapping priority predicates for {@code class-could-be-record}
 * and the {@code lombok-*} rules so a single class is never spammed by competing diagnostics.
 */
@UtilityClass
final class BoilerplateRulesSupport {
    enum DataClassKind {
        NONE,
        VALUE,
        DATA
    }

    private static final Set<String> JPA_ANNOTATIONS = Set.of(
            "jakarta.persistence.Entity",
            "javax.persistence.Entity",
            "jakarta.persistence.MappedSuperclass",
            "javax.persistence.MappedSuperclass",
            "jakarta.persistence.Embeddable",
            "javax.persistence.Embeddable",
            "jakarta.persistence.Table",
            "javax.persistence.Table",
            "org.springframework.data.mongodb.core.mapping.Document",
            "org.springframework.data.neo4j.core.schema.Node",
            "org.springframework.data.redis.core.RedisHash",
            "software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean"
    );

    private static final Set<String> FRAMEWORK_CLASS_ANNOTATIONS = Set.of(
            "org.springframework.stereotype.Component",
            "org.springframework.stereotype.Service",
            "org.springframework.stereotype.Repository",
            "org.springframework.stereotype.Controller",
            "org.springframework.web.bind.annotation.RestController",
            "org.springframework.context.annotation.Configuration",
            "org.springframework.boot.autoconfigure.SpringBootApplication",
            "org.springframework.boot.context.properties.ConfigurationProperties",
            "jakarta.inject.Singleton",
            "javax.inject.Singleton",
            "jakarta.enterprise.context.ApplicationScoped",
            "javax.enterprise.context.ApplicationScoped",
            "jakarta.enterprise.context.RequestScoped",
            "javax.enterprise.context.RequestScoped",
            "jakarta.enterprise.context.SessionScoped",
            "javax.enterprise.context.SessionScoped",
            "jakarta.enterprise.context.Dependent",
            "javax.enterprise.context.Dependent",
            "jakarta.inject.Named",
            "javax.inject.Named",
            "io.micronaut.http.annotation.Controller",
            "io.micronaut.context.annotation.Bean",
            "io.micronaut.context.annotation.Factory",
            "io.micronaut.context.annotation.ConfigurationProperties",
            "io.quarkus.runtime.annotations.ConfigRoot",
            "com.google.auto.value.AutoValue",
            "org.immutables.value.Value.Immutable",
            "dagger.Module",
            "dagger.Component"
    );

    private static final Set<String> FIELD_DI_ANNOTATIONS = Set.of(
            "javax.inject.Inject",
            "jakarta.inject.Inject",
            "org.springframework.beans.factory.annotation.Autowired",
            "javax.persistence.PersistenceContext",
            "jakarta.persistence.PersistenceContext",
            "javax.annotation.Resource",
            "jakarta.annotation.Resource",
            "org.springframework.beans.factory.annotation.Value",
            "io.micronaut.context.annotation.Value",
            "org.eclipse.microprofile.config.inject.ConfigProperty"
    );

    private static final Set<String> RESOURCE_OR_CONCURRENCY_TYPES = Set.of(
            "java.util.concurrent.Semaphore",
            "java.util.concurrent.CountDownLatch",
            "java.util.concurrent.CyclicBarrier",
            "java.util.concurrent.Phaser",
            "java.util.concurrent.Exchanger",
            "java.util.concurrent.Executor",
            "java.util.concurrent.ExecutorService",
            "java.util.concurrent.ScheduledExecutorService",
            "java.util.concurrent.ThreadPoolExecutor",
            "java.util.concurrent.ForkJoinPool",
            "java.util.concurrent.BlockingQueue",
            "java.util.concurrent.ArrayBlockingQueue",
            "java.util.concurrent.LinkedBlockingQueue",
            "java.util.concurrent.ConcurrentHashMap",
            "java.util.concurrent.CompletableFuture",
            "java.util.concurrent.Future",
            "java.lang.Thread",
            "java.lang.ThreadLocal",
            "java.lang.AutoCloseable",
            "java.io.Closeable",
            "java.io.InputStream",
            "java.io.OutputStream",
            "java.io.Reader",
            "java.io.Writer",
            "java.io.PrintStream",
            "java.io.PrintWriter",
            "java.io.RandomAccessFile",
            "java.net.Socket",
            "java.net.ServerSocket",
            "java.net.http.HttpClient",
            "java.util.Random",
            "java.security.SecureRandom",
            "org.slf4j.Logger",
            "org.apache.logging.log4j.Logger",
            "java.util.logging.Logger",
            "org.apache.commons.logging.Log",
            "org.jboss.logging.Logger"
    );

    private static final Set<String> RECORD_DISQUALIFYING_LOMBOK = Set.of(
            "Value", "Data", "Builder", "SuperBuilder"
    );

    static final Set<String> LOMBOK_LOGGER_ANNOTATIONS = Set.of(
            "Slf4j", "Log4j2", "Log", "CommonsLog", "JBossLog", "CustomLog", "Flogger", "XSlf4j"
    );

    static boolean isJpaEntity(DeclFact d) {
        for (var a : d.annotations()) {
            if (JPA_ANNOTATIONS.contains(a.fqName())) return true;
        }
        return false;
    }

    static boolean isFrameworkBeanOrEntity(DeclFact d, ClassStructureFact cs) {
        if (d.isConfigClass() || isJpaEntity(d)) return true;
        for (var a : d.annotations()) {
            if (FRAMEWORK_CLASS_ANNOTATIONS.contains(a.fqName())) return true;
        }
        for (var f : cs.instanceFields()) {
            for (var a : f.otherAnnotations()) {
                if (FIELD_DI_ANNOTATIONS.contains(a)) return true;
            }
        }
        return false;
    }

    static boolean hasResourceOrConcurrencyField(ClassStructureFact cs) {
        for (var f : cs.instanceFields()) {
            if (isResourceOrConcurrencyType(f.typeFq())) return true;
        }
        return false;
    }

    static boolean isResourceOrConcurrencyType(String typeFq) {
        if (typeFq == null || typeFq.isEmpty()) return false;
        return RESOURCE_OR_CONCURRENCY_TYPES.contains(typeFq)
                || typeFq.startsWith("java.util.concurrent.locks.")
                || typeFq.startsWith("java.util.concurrent.atomic.")
                || typeFq.startsWith("java.nio.channels.")
                || typeFq.startsWith("java.sql.")
                || typeFq.startsWith("javax.sql.");
    }

    static boolean hasCollectionMutation(Program program, FieldStructureFact field) {
        for (var r : program.refsByTarget.getOrDefault(field.key(), List.of())) {
            if (r.kind() == RefKind.MUTATE_COLLECTION) return true;
        }
        return false;
    }

    static boolean hasSubclasses(Program program, DeclFact d) {
        return !program.implementorsBySuperFq.getOrDefault(d.fqName(), Set.of()).isEmpty();
    }

    static boolean isRecordCandidate(Program program, DeclEntry entry, ClassStructureFact cs) {
        var d = entry.decl();
        if (entry.unit().effectiveLanguageLevel() < 16) return false;
        if (cs.isInnerNonStatic() || cs.isSealed()) return false;
        if (!cs.extendsObject() || hasSubclasses(program, d)) return false;
        if (cs.instanceFields().isEmpty()) return false;
        if (cs.hasSynchronizedMembers() || cs.hasCustomSerialization()
                || cs.hasInstanceInitializerBlock() || cs.hasNativeMethods()) {
            return false;
        }
        for (var la : RECORD_DISQUALIFYING_LOMBOK) {
            if (cs.lombokAnnotations().contains(la)) return false;
        }
        if (isFrameworkBeanOrEntity(d, cs) || hasResourceOrConcurrencyField(cs)) return false;

        var hasArrayField = false;
        for (var f : cs.instanceFields()) {
            if (!f.isFinal() || f.isVolatile() || f.isTransient() || f.hasInitializer()) return false;
            if (hasCollectionMutation(program, f)) return false;
            if (f.typeFq().endsWith("[]")) hasArrayField = true;
        }
        // Records compare array components by reference (==), not Arrays.equals
        if (hasArrayField && (cs.hasBoilerplateEquals() || hasHandWrittenEquals(program, d))) {
            return false;
        }

        // Must have >= 1 canonical record-compatible ctor and all ctors must be record-compatible
        if (cs.constructors().isEmpty()) return false;
        CtorStructureFact canonical = null;
        for (var c : cs.constructors()) {
            if (c.hasAnnotations() || c.hasAnnotatedParams()) return false;
            if (c.recordCompatibleCanonical()) {
                canonical = c;
            } else if (!c.recordCompatibleDelegating()) {
                return false;
            }
        }
        if (canonical == null) return false;
        // JLS 8.10.4: canonical constructor cannot be less accessible than the record itself
        if (Program.visibilityRank(canonical.visibility()) < Program.visibilityRank(d.visibility())) {
            return false;
        }

        // Genuine data carrier: every instance field exposed via non-private getter OR public final
        var gettersByField = validAccessorsByField(cs, true);
        var usesBeanGetter = false;
        for (var f : cs.instanceFields()) {
            var getter = gettersByField.get(f.name());
            var isPublicFinal = f.visibility() == Visibility.PUBLIC;
            if (getter == null && !isPublicFinal) {
                return false;
            }
            if (getter != null
                    && (getter.style() == AccessorStyle.STANDARD_GET || getter.style() == AccessorStyle.STANDARD_IS)
                    && !hasFluentGetterForField(cs, f.name())) {
                usesBeanGetter = true;
            }
        }

        // Public API safety: never suggest renaming getX()/isX() to x() on published library APIs
        if (program.isExternalApi(entry) && usesBeanGetter) {
            return false;
        }
        return true;
    }

    static boolean isUtilityClassCandidate(Program program, DeclEntry entry, ClassStructureFact cs) {
        if (!entry.unit().hasLombok()) return false;
        var d = entry.decl();
        if (cs.isInnerNonStatic()) return false;
        if (!cs.extendsObject() || !d.supertypes().isEmpty()) return false;
        if (cs.lombokAnnotations().contains("UtilityClass")) return false;
        if (hasMainMethod(program, d) || cs.hasInstanceInitializerBlock() || isFrameworkBeanOrEntity(d, cs)) return false;
        if (cs.staticFieldCount() + cs.staticMethodCount() == 0) return false;
        if (!cs.instanceFields().isEmpty() || cs.instanceMethodCount() > 0) return false;
        if (hasSubclasses(program, d)) return false;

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
        if (isRecordCandidate(program, entry, cs)) {
            return DataClassKind.NONE;
        }
        return classifyDataClassUnchecked(program, entry, cs);
    }

    private static DataClassKind classifyDataClassUnchecked(Program program, DeclEntry entry, ClassStructureFact cs) {
        if (!entry.unit().hasLombok()) return DataClassKind.NONE;
        var d = entry.decl();
        if (cs.isInnerNonStatic() || cs.isSealed()) {
            return DataClassKind.NONE;
        }
        if (cs.lombokAnnotations().contains("Data") || cs.lombokAnnotations().contains("Value")) {
            return DataClassKind.NONE;
        }
        if (cs.instanceFields().isEmpty()) return DataClassKind.NONE;
        if (cs.hasSynchronizedMembers() || cs.hasCustomSerialization()
                || cs.hasInstanceInitializerBlock() || cs.hasNativeMethods()) {
            return DataClassKind.NONE;
        }
        if (isFrameworkBeanOrEntity(d, cs) || hasResourceOrConcurrencyField(cs)) {
            return DataClassKind.NONE;
        }

        var getters = validAccessorsByField(cs, true);
        var nonFinalCount = 0;
        for (var f : cs.instanceFields()) {
            if (!f.isFinal()) nonFinalCount++;
        }

        // Case A: @Value for immutable data carrier that cannot be a record
        if (nonFinalCount == 0 && !hasSubclasses(program, d)) {
            var eligibleFields = true;
            for (var f : cs.instanceFields()) {
                if (f.isVolatile() || f.isTransient() || f.hasInitializer()
                        || hasCollectionMutation(program, f)
                        || !getters.containsKey(f.name())) {
                    eligibleFields = false;
                    break;
                }
            }
            if (eligibleFields && hasMatchingPureAllArgsCtor(cs)) {
                return DataClassKind.VALUE;
            }
        }

        // Case B: @Data for mutable data carrier with boilerplate getters & setters covering fields
        if (nonFinalCount > 0) {
            var setters = validAccessorsByField(cs, false);
            var coveredGetters = 0;
            var coveredSetters = 0;
            for (var f : cs.instanceFields()) {
                if (f.isVolatile() || f.isTransient()) return DataClassKind.NONE;
                if (getters.containsKey(f.name())) coveredGetters++;
                if (!f.isFinal() && setters.containsKey(f.name())) coveredSetters++;
            }
            if (coveredGetters == cs.instanceFields().size() && coveredSetters == nonFinalCount) {
                return DataClassKind.DATA;
            }
        }
        return DataClassKind.NONE;
    }

    private static Map<String, AccessorFact> validAccessorsByField(ClassStructureFact cs, boolean getters) {
        var map = new HashMap<String, AccessorFact>();
        for (var a : cs.accessors()) {
            if (a.isGetter() == getters && isEligibleAccessor(a)) {
                map.putIfAbsent(a.fieldName(), a);
            }
        }
        return map;
    }

    private static boolean hasMainMethod(Program program, DeclFact owner) {
        for (var m : program.declsByOwner.getOrDefault(owner.key(), List.of())) {
            var md = m.decl();
            if (md.kind() == DeclKind.METHOD && md.body() != null && md.body().isMainMethod()) {
                return true;
            }
        }
        return false;
    }

    static boolean isEligibleAccessor(AccessorFact a) {
        return !a.isOverride()
                && !a.hasAnnotations()
                && !a.isSynchronized()
                && a.typeMatchesField()
                && a.visibility() != Visibility.PRIVATE;
    }

    static String accessLevelSuffix(Visibility vis) {
        return switch (vis) {
            case PUBLIC -> "";
            case PACKAGE -> "(access = AccessLevel.PACKAGE)";
            case PROTECTED -> "(access = AccessLevel.PROTECTED)";
            case PRIVATE -> "(access = AccessLevel.PRIVATE)";
        };
    }

    static String accessorStyleNote(List<AccessorFact> accessors) {
        var hasFluent = false;
        var hasChain = false;
        for (var a : accessors) {
            if (a.style() == AccessorStyle.FLUENT_GET || a.style() == AccessorStyle.FLUENT_SET) {
                hasFluent = true;
            } else if (a.style() == AccessorStyle.CHAINED_SET) {
                hasChain = true;
            }
        }
        if (hasFluent) return " with `@Accessors(fluent = true)`";
        if (hasChain) return " with `@Accessors(chain = true)`";
        return "";
    }

    private static boolean hasFluentGetterForField(ClassStructureFact cs, String fieldName) {
        for (var a : cs.accessors()) {
            if (a.style() == AccessorStyle.FLUENT_GET && a.fieldName().equals(fieldName) && isEligibleAccessor(a)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMatchingPureAllArgsCtor(ClassStructureFact cs) {
        for (var c : cs.constructors()) {
            if (c.isPureFieldAssignment()
                    && c.assignsAllLombokFieldsInOrder()
                    && !c.hasAnnotations()
                    && !c.hasAnnotatedParams()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasHandWrittenEquals(Program program, DeclFact owner) {
        for (var m : program.declsByOwner.getOrDefault(owner.key(), List.of())) {
            var md = m.decl();
            if (md.kind() == DeclKind.METHOD && !md.isSynthetic() && md.name().equals("equals")
                    && md.params().size() == 1 && md.params().get(0).type().fqName().equals("java.lang.Object")) {
                return true;
            }
        }
        return false;
    }
}

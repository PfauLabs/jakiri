package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.analyzeSingleProject;
import static org.assertj.core.api.Assertions.*;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import io.pfaulabs.jakiri.semantic.BuildModel.UnitModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests for declarative Spring Boot & DI framework models:
 * DI-instantiated beans, proxy visibility safety, SpEL expression member references,
 * and blocking-in-async presets for Spring Data / JDBC / JPA / RestClient.
 */
final class SpringBootModelsTest {

    @Test
    void serviceComponentRepositoryCatchDeadPublicMethodsWhileKeepingPolymorphicAndFrameworkMembersLive(
            @TempDir Path dir
    ) throws IOException {
        var files = new LinkedHashMap<String, String>();
        addSpringCoreStubs(files);
        files.put("org/springframework/ai/mcp/annotation/McpTool.java", """
                package org.springframework.ai.mcp.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface McpTool { String name() default ""; }
                """);
        files.put("demo/Strategy.java", """
                package demo;
                public interface Strategy {
                    String execute(String input);
                }
                """);
        files.put("demo/FastStrategy.java", """
                package demo;
                import org.springframework.stereotype.Service;
                @Service
                public class FastStrategy implements Strategy {
                    public FastStrategy() {}
                    @Override
                    public String execute(String input) { return input.trim(); }
                    public void deadHelper() {}
                }
                """);
        files.put("demo/CustomService.java", """
                package demo;
                import java.lang.annotation.*;
                import org.springframework.stereotype.Service;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.TYPE)
                @Service
                public @interface CustomService {}
                """);
        files.put("demo/ComposedBean.java", """
                package demo;
                @CustomService
                public class ComposedBean {
                    public void usedViaMcp() {}
                    public void deadOnComposed() {}
                }
                """);
        files.put("demo/ToolBean.java", """
                package demo;
                import org.springframework.ai.mcp.annotation.McpTool;
                import org.springframework.stereotype.Component;
                @Component
                public class ToolBean {
                    @McpTool(name = "ping")
                    public String ping() { return "pong"; }
                    public void deadOnComponent() {}
                }
                """);
        files.put("demo/UserController.java", """
                package demo;
                import java.util.List;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                public class UserController {
                    private final List<Strategy> strategies;
                    private final ComposedBean composed;
                    public UserController(List<Strategy> strategies, ComposedBean composed) {
                        this.strategies = strategies;
                        this.composed = composed;
                    }
                    public String handle(String in) {
                        composed.usedViaMcp();
                        return strategies.get(0).execute(in);
                    }
                }
                """);

        var report = analyzeSingleProject(dir, files, Map.of(), false, "unwired-code");
        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.FastStrategy#deadHelper()",
                        "demo.ComposedBean#deadOnComposed()",
                        "demo.ToolBean#deadOnComponent()"
                );
    }

    @Test
    void proxyTypeAndMethodAnnotationsProtectPublicMethodsFromOverwideVisibility(@TempDir Path dir) throws IOException {
        var files = new LinkedHashMap<String, String>();
        addSpringCoreStubs(files);
        files.put("org/springframework/transaction/annotation/Transactional.java", """
                package org.springframework.transaction.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target({ElementType.TYPE, ElementType.METHOD})
                public @interface Transactional {}
                """);
        files.put("org/springframework/cache/annotation/Cacheable.java", """
                package org.springframework.cache.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.METHOD)
                public @interface Cacheable { String value() default ""; }
                """);
        files.put("demo/BaseTxService.java", """
                package demo;
                import org.springframework.transaction.annotation.Transactional;
                @Transactional
                public abstract class BaseTxService {}
                """);
        files.put("demo/OrderService.java", """
                package demo;
                import org.springframework.stereotype.Service;
                import org.springframework.transaction.annotation.Transactional;
                @Service
                @Transactional
                public class OrderService {
                    public String createOrder() { return "ok"; }
                }
                """);
        files.put("demo/InheritedTxService.java", """
                package demo;
                import org.springframework.stereotype.Service;
                @Service
                public class InheritedTxService extends BaseTxService {
                    public String save() { return "saved"; }
                }
                """);
        files.put("demo/PlainService.java", """
                package demo;
                import org.springframework.cache.annotation.Cacheable;
                import org.springframework.stereotype.Service;
                @Service
                public class PlainService {
                    @Cacheable("items")
                    public String cachedLookup() { return internalHelper(); }
                    public String internalHelper() { return "x"; }
                    public String samePkgOnly() { return "y"; }
                }
                """);
        files.put("demo/OrderController.java", """
                package demo;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                public class OrderController {
                    private final OrderService orders;
                    private final InheritedTxService inherited;
                    private final PlainService plain;
                    public OrderController(OrderService orders, InheritedTxService inherited, PlainService plain) {
                        this.orders = orders;
                        this.inherited = inherited;
                        this.plain = plain;
                    }
                    public String run() {
                        return orders.createOrder() + inherited.save() + plain.cachedLookup() + plain.samePkgOnly();
                    }
                }
                """);

        var report = analyzeSingleProject(dir, files, Map.of(), false, "overwide-visibility");
        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.PlainService#internalHelper()",
                        "demo.PlainService#samePkgOnly()"
                );
    }

    @Test
    void spelExprRefAttributesKeepBeanSelfAndTypeTargetsLiveWithoutFalseMatches(@TempDir Path dir)
            throws IOException {
        var files = new LinkedHashMap<String, String>();
        addSpringCoreStubs(files);
        files.put("org/springframework/security/access/prepost/PreAuthorize.java", """
                package org.springframework.security.access.prepost;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface PreAuthorize { String value(); }
                """);
        files.put("org/springframework/cache/annotation/Cacheable.java", """
                package org.springframework.cache.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Cacheable {
                    String value() default "";
                    String condition() default "";
                    String unless() default "";
                }
                """);
        files.put("org/springframework/beans/factory/annotation/Value.java", """
                package org.springframework.beans.factory.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Value { String value(); }
                """);
        files.put("org/springframework/context/annotation/Configuration.java", """
                package org.springframework.context.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Configuration {}
                """);
        files.put("org/springframework/context/annotation/Bean.java", """
                package org.springframework.context.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Bean { String[] value() default {}; String[] name() default {}; }
                """);
        files.put("demo/GuardService.java", """
                package demo;
                import org.springframework.stereotype.Service;
                @Service("guard")
                public class GuardService {
                    public boolean canEdit(long id) { return id > 0; }
                    public void deadGuardMethod() {}
                }
                """);
        files.put("demo/FeatureFlags.java", """
                package demo;
                import org.springframework.stereotype.Component;
                @Component
                public class FeatureFlags {
                    public boolean isBetaEnabled() { return true; }
                    public boolean deadFlag() { return false; }
                }
                """);
        files.put("demo/PolicyChecker.java", """
                package demo;
                public class PolicyChecker {
                    public boolean allow(String user) { return user != null; }
                    public boolean deadPolicy() { return false; }
                }
                """);
        files.put("demo/AuthUtil.java", """
                package demo;
                public final class AuthUtil {
                    private AuthUtil() {}
                    public static boolean isAdmin() { return true; }
                    public static boolean deadCheck() { return false; }
                }
                """);
        files.put("demo/AppConfig.java", """
                package demo;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;
                @Configuration
                public class AppConfig {
                    @Bean("policy")
                    public PolicyChecker policyChecker() { return new PolicyChecker(); }
                }
                """);
        files.put("demo/ItemService.java", """
                package demo;
                import org.springframework.beans.factory.annotation.Value;
                import org.springframework.cache.annotation.Cacheable;
                import org.springframework.security.access.prepost.PreAuthorize;
                import org.springframework.stereotype.Service;
                @Service
                public class ItemService {
                    @Value("${mail.from:noreply@example.com}")
                    private String from;

                    @PreAuthorize("@guard.canEdit(#id) and @featureFlags.betaEnabled and @policy.allow(#user) and T(demo.AuthUtil).isAdmin()")
                    @Cacheable(value = "items", condition = "#root.target.isCacheable(#id)", unless = "#this.shouldSkip(#result)")
                    public String load(long id, String user) { return from + id + user; }

                    public boolean isCacheable(long id) { return id > 0; }
                    public boolean shouldSkip(String res) { return res == null; }

                    @PreAuthorize("isAuthenticated()")
                    public void deadSecuredMethod() {}
                }
                """);
        files.put("demo/ItemController.java", """
                package demo;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                public class ItemController {
                    private final ItemService items;
                    public ItemController(ItemService items) { this.items = items; }
                    public String get(long id) { return items.load(id, "u"); }
                }
                """);

        var report = analyzeSingleProject(
                dir, files, Map.of(), false, List.of(), List.of(), 21, Set.of("unwired-code", "overwide-visibility"));
        assertThat(report.findings())
                .filteredOn(f -> f.rule().name().equals("unwired-code"))
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.GuardService#deadGuardMethod()",
                        "demo.FeatureFlags#deadFlag()",
                        "demo.PolicyChecker#deadPolicy()",
                        "demo.AuthUtil#deadCheck()",
                        "demo.ItemService#deadSecuredMethod()"
                );
        // Dead @PreAuthorize method must not suggest adding @PreAuthorize to binding_annotations
        assertThat(report.findings())
                .filteredOn(f -> f.key().equals("demo.ItemService#deadSecuredMethod()"))
                .singleElement()
                .satisfies(f -> assertThat(f.legitIf()).doesNotContain("PreAuthorize", "binding_annotations"));
        // SpEL-invoked methods are roots, so overwide-visibility stays silent on them
        assertThat(report.findings())
                .filteredOn(f -> f.rule().name().equals("overwide-visibility"))
                .extracting(Finding.Item::key)
                .doesNotContain(
                        "demo.GuardService#canEdit(long)",
                        "demo.FeatureFlags#isBetaEnabled()",
                        "demo.PolicyChecker#allow(java.lang.String)",
                        "demo.AuthUtil#isAdmin()",
                        "demo.ItemService#isCacheable(long)",
                        "demo.ItemService#shouldSkip(java.lang.String)"
                );
    }

    @Test
    void blockingInAsyncFlagsSpringDataJpaJdbcRestClientWhileKeepingReactiveClean(@TempDir Path dir)
            throws IOException {
        var files = new LinkedHashMap<String, String>();
        files.put("reactor/core/publisher/Mono.java", """
                package reactor.core.publisher;
                import java.util.function.Supplier;
                public class Mono<T> {
                    public static <T> Mono<T> fromSupplier(Supplier<? extends T> s) { return new Mono<>(); }
                    public Mono<T> subscribeOn(Object scheduler) { return this; }
                }
                """);
        files.put("reactor/core/scheduler/Schedulers.java", """
                package reactor.core.scheduler;
                public final class Schedulers {
                    public static Object boundedElastic() { return new Object(); }
                }
                """);
        files.put("org/springframework/data/repository/Repository.java", """
                package org.springframework.data.repository;
                public interface Repository<T, ID> {}
                """);
        files.put("org/springframework/data/repository/CrudRepository.java", """
                package org.springframework.data.repository;
                public interface CrudRepository<T, ID> extends Repository<T, ID> {
                    T findById(ID id);
                }
                """);
        files.put("org/springframework/data/jpa/repository/JpaRepository.java", """
                package org.springframework.data.jpa.repository;
                import org.springframework.data.repository.CrudRepository;
                public interface JpaRepository<T, ID> extends CrudRepository<T, ID> {}
                """);
        files.put("org/springframework/data/repository/reactive/ReactiveCrudRepository.java", """
                package org.springframework.data.repository.reactive;
                import org.springframework.data.repository.Repository;
                import reactor.core.publisher.Mono;
                public interface ReactiveCrudRepository<T, ID> extends Repository<T, ID> {
                    Mono<T> findById(ID id);
                }
                """);
        files.put("org/springframework/jdbc/core/simple/JdbcClient.java", """
                package org.springframework.jdbc.core.simple;
                import java.util.List;
                public interface JdbcClient {
                    StatementSpec sql(String sql);
                    interface StatementSpec {
                        <T> MappedQuerySpec<T> query(Class<T> type);
                        int update();
                    }
                    interface MappedQuerySpec<T> {
                        List<T> list();
                    }
                }
                """);
        files.put("jakarta/persistence/EntityManager.java", """
                package jakarta.persistence;
                public interface EntityManager {
                    <T> T find(Class<T> entityClass, Object primaryKey);
                    Object createQuery(String ql);
                }
                """);
        files.put("org/springframework/web/client/RestClient.java", """
                package org.springframework.web.client;
                import java.util.function.Function;
                public interface RestClient {
                    RequestHeadersSpec get();
                    interface RequestHeadersSpec {
                        RequestHeadersSpec uri(String uri);
                        <T> T exchange(Function<Object, T> handler);
                    }
                }
                """);
        files.put("demo/ReactiveService.java", """
                package demo;
                import jakarta.persistence.EntityManager;
                import java.util.List;
                import org.springframework.data.jpa.repository.JpaRepository;
                import org.springframework.data.repository.reactive.ReactiveCrudRepository;
                import org.springframework.jdbc.core.simple.JdbcClient;
                import org.springframework.web.client.RestClient;
                import reactor.core.publisher.Mono;
                import reactor.core.scheduler.Schedulers;

                interface UserJpaRepo extends JpaRepository<String, Long> {
                    String findByEmail(String email);
                }
                interface UserReactiveRepo extends ReactiveCrudRepository<String, Long> {
                    Mono<String> findByEmail(String email);
                }

                public class ReactiveService {
                    private final UserJpaRepo jpaRepo;
                    private final UserReactiveRepo reactiveRepo;
                    private final JdbcClient jdbcClient;
                    private final EntityManager em;
                    private final RestClient restClient;

                    public ReactiveService(
                            UserJpaRepo jpaRepo,
                            UserReactiveRepo reactiveRepo,
                            JdbcClient jdbcClient,
                            EntityManager em,
                            RestClient restClient
                    ) {
                        this.jpaRepo = jpaRepo;
                        this.reactiveRepo = reactiveRepo;
                        this.jdbcClient = jdbcClient;
                        this.em = em;
                        this.restClient = restClient;
                    }

                    public Mono<String> badJpa() {
                        return Mono.fromSupplier(() -> jpaRepo.findByEmail("a@b.com"));
                    }

                    public Mono<List<String>> badJdbcClient() {
                        return Mono.fromSupplier(() -> jdbcClient.sql("select 1").query(String.class).list());
                    }

                    public Mono<String> badEntityManager() {
                        return Mono.fromSupplier(() -> em.find(String.class, 1L));
                    }

                    public Mono<String> badRestClientExchange() {
                        return Mono.fromSupplier(() -> restClient.get().uri("/x").exchange(r -> "ok"));
                    }

                    public Mono<String> goodReactive() {
                        return reactiveRepo.findByEmail("a@b.com");
                    }

                    public Mono<String> goodOffloadedJpa() {
                        return Mono.fromSupplier(() -> jpaRepo.findById(1L))
                                .subscribeOn(Schedulers.boundedElastic());
                    }

                    public Mono<Object> goodQueryBuilderOnly() {
                        return Mono.fromSupplier(() -> em.createQuery("select 1"));
                    }
                }
                """);

        var report = analyzeSingleProject(dir, files, Map.of(), false, "blocking-in-async");
        assertThat(report.findings())
                .extracting(Finding.Item::message)
                .anyMatch(m -> m.contains("demo.UserJpaRepo.findByEmail"))
                .anyMatch(m -> m.contains("JdbcClient.MappedQuerySpec.list"))
                .anyMatch(m -> m.contains("jakarta.persistence.EntityManager.find"))
                .anyMatch(m -> m.contains("RestClient.RequestHeadersSpec.exchange"))
                .hasSize(4);
    }

    @Test
    void writeOnlyStateCatchesUnusedFieldOnServiceEvenWithJacksonAndAllowsMapCompute(@TempDir Path dir)
            throws IOException {
        var src = dir.resolve("src/main/java");
        var files = new LinkedHashMap<String, String>();
        addSpringCoreStubs(files);
        files.put("demo/OrderService.java", """
                package demo;
                import java.util.Map;
                import java.util.concurrent.ConcurrentHashMap;
                import org.springframework.stereotype.Service;
                @Service
                public class OrderService {
                    private final String unusedInjected;
                    private final Map<String, Integer> refCounts = new ConcurrentHashMap<>();

                    public OrderService(String unusedInjected) {
                        this.unusedInjected = unusedInjected;
                    }

                    public void touch(String k) {
                        refCounts.compute(k, (key, prev) -> prev == null ? 1 : prev + 1);
                    }
                }
                """);
        files.put("demo/App.java", """
                package demo;
                public class App {
                    public static void main(String[] args) {
                        new OrderService("x").touch("a");
                    }
                }
                """);
        for (var e : files.entrySet()) {
            var p = src.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
        }

        // Simulate Jackson on the classpath (reflective_serializer = true)
        var unit = new UnitModel(
                ":/main", ":", "main", false, false,
                List.of(src), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of("com.fasterxml.jackson.core:jackson-databind:2.17.1"),
                21, "21", "21", "UTF-8", List.of()
        );
        var model = new BuildModel(dir, List.of(unit), Set.of(), List.of("demo.App"), List.of());
        var report = Analyzer.analyze(model, Configuration.EMPTY, Set.of("write-only-state"), null, Map.of(), Set.of())
                .report();

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.OrderService#unusedInjected");
    }

    @Test
    void singletonInstantiatedAnnotationRespectsDaggerGuiceGuardAndInlineCustomModels(@TempDir Path dir)
            throws IOException {
        var src = dir.resolve("src/main/java");
        var files = new LinkedHashMap<String, String>();
        files.put("jakarta/inject/Singleton.java", """
                package jakarta.inject;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.TYPE)
                public @interface Singleton {}
                """);
        files.put("demo/DeadSingleton.java", """
                package demo;
                import jakarta.inject.Singleton;
                @Singleton
                public class DeadSingleton {
                    public void deadMethod() {}
                }
                """);
        files.put("demo/App.java", """
                package demo;
                public class App {
                    public static void main(String[] args) {}
                }
                """);
        for (var e : files.entrySet()) {
            var p = src.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
        }

        // Without Dagger/Guice: @Singleton type is rooted, only its deadMethod() is flagged
        var micronautUnit = new UnitModel(
                ":/main", ":", "main", false, false,
                List.of(src), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(),
                21, "21", "21", "UTF-8", List.of()
        );
        var micronautReport = Analyzer.analyze(
                new BuildModel(dir, List.of(micronautUnit), Set.of(), List.of("demo.App"), List.of()),
                Configuration.EMPTY, Set.of("unwired-code"), null, Map.of(), Set.of()
        ).report();
        assertThat(micronautReport.findings())
                .extracting(Finding.Item::key)
                .containsExactly("demo.DeadSingleton#deadMethod()");

        // With Dagger on classpath: @Singleton is NOT a root -> whole DeadSingleton class is flagged
        var daggerUnit = new UnitModel(
                ":/main", ":", "main", false, false,
                List.of(src), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of("com.google.dagger:dagger:2.51"),
                21, "21", "21", "UTF-8", List.of()
        );
        var daggerReport = Analyzer.analyze(
                new BuildModel(dir, List.of(daggerUnit), Set.of(), List.of("demo.App"), List.of()),
                Configuration.EMPTY, Set.of("unwired-code"), null, Map.of(), Set.of()
        ).report();
        assertThat(daggerReport.findings())
                .filteredOn(f -> f.key().startsWith("demo."))
                .extracting(Finding.Item::key)
                .containsExactly("demo.DeadSingleton");
    }

    private static void addSpringCoreStubs(Map<String, String> files) {
        files.put("org/springframework/stereotype/Component.java", """
                package org.springframework.stereotype;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.TYPE)
                public @interface Component { String value() default ""; }
                """);
        files.put("org/springframework/stereotype/Service.java", """
                package org.springframework.stereotype;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.TYPE)
                @Component
                public @interface Service { String value() default ""; }
                """);
        files.put("org/springframework/stereotype/Controller.java", """
                package org.springframework.stereotype;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.TYPE)
                @Component
                public @interface Controller { String value() default ""; }
                """);
        files.put("org/springframework/web/bind/annotation/RestController.java", """
                package org.springframework.web.bind.annotation;
                import java.lang.annotation.*;
                import org.springframework.stereotype.Controller;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.TYPE)
                @Controller
                public @interface RestController { String value() default ""; }
                """);
    }
}

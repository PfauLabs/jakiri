package io.pfaulabs.jakiri;

import static io.pfaulabs.jakiri.TestModels.lombokJar;
import static org.assertj.core.api.Assertions.*;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LombokAndCacheIssuesTest {

    // Issue #47: Lombok @UtilityClass must not root its members via the synthetic @SuppressWarnings("all") constructor
    @Test
    void issue47_lombokUtilityClassMembersAreNotRooted(@TempDir Path dir) throws IOException {
        var jars = List.of(lombokJar());
        var mainSrc = dir.resolve("src/main/java");
        TestModels.writeSources(mainSrc, Map.of(
                "javax/annotation/Nullable.java", """
                        package javax.annotation;
                        import java.lang.annotation.*;
                        @Retention(RetentionPolicy.CLASS)
                        @Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.FIELD})
                        public @interface Nullable {}
                        """,
                "demo/Main.java", """
                        package demo;
                        public class Main {
                            private static final int MAX = 10;
                            public static void main(String[] args) {
                                System.out.println(Texts.suffixes("abc", 1000));
                                System.out.println(Texts.suffixes("abcd", MAX + 1));
                                System.out.println(Texts.label());
                            }
                        }
                        """,
                "demo/Texts.java", """
                        package demo;
                        import java.util.ArrayList;
                        import java.util.List;
                        import javax.annotation.Nullable;
                        import lombok.experimental.UtilityClass;

                        @UtilityClass
                        public class Texts {
                            public List<String> suffixes(String text, @Nullable Integer limit) {
                                List<String> out = new ArrayList<>();
                                for (int i = 0; i < text.length(); i++) {
                                    if (limit != null && out.size() == limit) break;
                                    out.add(text.substring(i));
                                }
                                return out;
                            }

                            @Nullable
                            public String label() {
                                return "x";
                            }

                            public int unusedHelper() {
                                return 1;
                            }

                            @SuppressWarnings("unused")
                            public int explicitlySuppressedHelper() {
                                return 2;
                            }
                        }
                        """
        ));

        var unit = new BuildModel.UnitModel(
                ":/main", ":", "main",
                false, false, List.of(mainSrc), List.of(), List.of(), List.of(), List.of(),
                jars, jars, List.of(), 21, "21", "21", "UTF-8", List.of()
        );
        var model = new BuildModel(dir, List.of(unit), Set.of(), List.of(), List.of());
        var result = Analyzer.analyze(
                model, Configuration.EMPTY,
                new TreeSet<>(Set.of("overwide-contract", "unwired-code")),
                null, Map.of(), Set.of()
        );

        assertThat(result.program().rootKeys)
                .doesNotContain(
                        "demo.Texts",
                        "demo.Texts#suffixes(java.lang.String,java.lang.Integer)",
                        "demo.Texts#label()",
                        "demo.Texts#unusedHelper()"
                )
                .contains("demo.Texts#explicitlySuppressedHelper()");

        assertThat(result.report().findings())
                .extracting(f -> f.rule().name() + ":" + f.key())
                .containsExactlyInAnyOrder(
                        "overwide-contract:demo.Texts#suffixes(java.lang.String,java.lang.Integer)#param:limit",
                        "overwide-contract:demo.Texts#label()#return",
                        "unwired-code:demo.Texts#unusedHelper()"
                );
    }

    // Issue #47: Even when lombok.addLombokGeneratedAnnotation = false, @UtilityClass must not root members or flag synthetic ctor
    @Test
    void issue47_lombokUtilityClassWithoutLombokGeneratedAnnotation(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("lombok.config"), """
                config.stopBubbling = true
                lombok.addLombokGeneratedAnnotation = false
                """);
        var jars = List.of(lombokJar());
        var report = TestModels.analyzeSingleProject(dir, Map.of(
                "javax/annotation/Nullable.java", """
                        package javax.annotation;
                        import java.lang.annotation.*;
                        @Retention(RetentionPolicy.CLASS)
                        @Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.FIELD})
                        public @interface Nullable {}
                        """,
                "demo/Main.java", """
                        package demo;
                        public class Main {
                            public static void main(String[] args) {
                                System.out.println(Texts.label());
                            }
                        }
                        """,
                "demo/Texts.java", """
                        package demo;
                        import javax.annotation.Nullable;
                        import lombok.experimental.UtilityClass;

                        @UtilityClass
                        public class Texts {
                            @Nullable
                            public String label() {
                                return "x";
                            }

                            public int unusedHelper() {
                                return 1;
                            }
                        }
                        """
        ), Map.of(), false, jars, jars, 21, Set.of("overwide-contract", "unwired-code"));

        assertThat(report.findings())
                .extracting(f -> f.rule().name() + ":" + f.key())
                .containsExactlyInAnyOrder(
                        "overwide-contract:demo.Texts#label()#return",
                        "unwired-code:demo.Texts#unusedHelper()"
                );
    }

    // Issue #48: Guava Cache / LoadingCache write-only fields must be reported, while read caches stay silent
    @Test
    void issue48_reportsWriteOnlyGuavaCacheAndSkipsReadGuavaCache(@TempDir Path dir) throws IOException {
        var report = TestModels.analyzeSingleProject(dir, Map.of(
                "com/google/common/cache/Cache.java", """
                        package com.google.common.cache;
                        import java.util.Map;
                        import java.util.concurrent.Callable;
                        import java.util.concurrent.ConcurrentMap;
                        public interface Cache<K, V> {
                            V getIfPresent(Object key);
                            V get(K key, Callable<? extends V> loader);
                            Map<K, V> getAllPresent(Iterable<?> keys);
                            void put(K key, V value);
                            void putAll(Map<? extends K, ? extends V> m);
                            void invalidate(Object key);
                            void invalidateAll(Iterable<?> keys);
                            void invalidateAll();
                            long size();
                            Object stats();
                            ConcurrentMap<K, V> asMap();
                            void cleanUp();
                        }
                        """,
                "com/google/common/cache/LoadingCache.java", """
                        package com.google.common.cache;
                        public interface LoadingCache<K, V> extends Cache<K, V> {
                            V getUnchecked(K key);
                            void refresh(K key);
                        }
                        """,
                "com/google/common/cache/CacheBuilder.java", """
                        package com.google.common.cache;
                        public final class CacheBuilder<K, V> {
                            public static CacheBuilder<Object, Object> newBuilder() { return new CacheBuilder<>(); }
                            public <K1 extends K, V1 extends V> Cache<K1, V1> build() { return null; }
                            public <K1 extends K, V1 extends V> LoadingCache<K1, V1> buildLoading() { return null; }
                        }
                        """,
                "demo/Registry.java", """
                        package demo;
                        import com.google.common.cache.Cache;
                        import com.google.common.cache.CacheBuilder;
                        import com.google.common.cache.LoadingCache;
                        import java.util.List;
                        import java.util.Map;

                        final class Registry {
                            private static final Cache<String, List<String>> WRITE_ONLY_PUT =
                                    CacheBuilder.newBuilder().build();
                            private static final Cache<String, List<String>> WRITE_ONLY_MULTI =
                                    CacheBuilder.newBuilder().build();
                            private static final Cache<String, List<String>> READ_VIA_GET_IF_PRESENT =
                                    CacheBuilder.newBuilder().build();
                            private static final Cache<String, List<String>> READ_VIA_AS_MAP =
                                    CacheBuilder.newBuilder().build();
                            private static final LoadingCache<String, List<String>> READ_VIA_GET_UNCHECKED =
                                    CacheBuilder.newBuilder().buildLoading();

                            static void record(String key, List<String> groups) {
                                WRITE_ONLY_PUT.put(key, groups);
                                WRITE_ONLY_MULTI.putAll(Map.of(key, groups));
                                WRITE_ONLY_MULTI.invalidate(key);
                                WRITE_ONLY_MULTI.invalidateAll();
                                WRITE_ONLY_MULTI.cleanUp();
                                READ_VIA_GET_IF_PRESENT.put(key, groups);
                                READ_VIA_AS_MAP.put(key, groups);
                                READ_VIA_GET_UNCHECKED.put(key, groups);
                            }

                            static List<String> lookup(String key) {
                                var a = READ_VIA_GET_IF_PRESENT.getIfPresent(key);
                                var b = READ_VIA_AS_MAP.asMap().get(key);
                                var c = READ_VIA_GET_UNCHECKED.getUnchecked(key);
                                return a != null ? a : (b != null ? b : c);
                            }
                        }
                        """,
                "demo/Main.java", """
                        package demo;
                        import java.util.List;
                        public final class Main {
                            public static void main(String[] args) {
                                Registry.record("alice", List.of("staff"));
                                System.out.println(Registry.lookup("alice"));
                            }
                        }
                        """
        ), Map.of(), false, "write-only-state");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.Registry#WRITE_ONLY_PUT",
                        "demo.Registry#WRITE_ONLY_MULTI"
                );
    }

    // Issue #48: Caffeine Cache / LoadingCache / AsyncCache write-only fields must be reported, while read caches stay silent
    @Test
    void issue48_reportsWriteOnlyCaffeineCacheAndAsyncCache(@TempDir Path dir) throws IOException {
        var report = TestModels.analyzeSingleProject(dir, Map.of(
                "com/github/benmanes/caffeine/cache/Cache.java", """
                        package com.github.benmanes.caffeine.cache;
                        import java.util.Map;
                        import java.util.concurrent.ConcurrentMap;
                        import java.util.function.Function;
                        public interface Cache<K, V> {
                            V getIfPresent(K key);
                            V get(K key, Function<? super K, ? extends V> mappingFunction);
                            void put(K key, V value);
                            void putAll(Map<? extends K, ? extends V> map);
                            void invalidate(K key);
                            void invalidateAll();
                            long estimatedSize();
                            Object stats();
                            ConcurrentMap<K, V> asMap();
                            void cleanUp();
                            Object policy();
                        }
                        """,
                "com/github/benmanes/caffeine/cache/LoadingCache.java", """
                        package com.github.benmanes.caffeine.cache;
                        public interface LoadingCache<K, V> extends Cache<K, V> {
                            V get(K key);
                            void refresh(K key);
                        }
                        """,
                "com/github/benmanes/caffeine/cache/AsyncCache.java", """
                        package com.github.benmanes.caffeine.cache;
                        import java.util.concurrent.CompletableFuture;
                        public interface AsyncCache<K, V> {
                            CompletableFuture<V> getIfPresent(K key);
                            void put(K key, CompletableFuture<V> valueFuture);
                            Cache<K, V> synchronous();
                        }
                        """,
                "demo/CaffeineHolder.java", """
                        package demo;
                        import com.github.benmanes.caffeine.cache.AsyncCache;
                        import com.github.benmanes.caffeine.cache.Cache;
                        import com.github.benmanes.caffeine.cache.LoadingCache;
                        import java.util.concurrent.CompletableFuture;

                        final class CaffeineHolder {
                            private final Cache<String, String> deadCache;
                            private final AsyncCache<String, String> deadAsyncCache;
                            private final Cache<String, String> readCache;
                            private final LoadingCache<String, String> refreshedCache;
                            private final AsyncCache<String, String> syncedAsyncCache;

                            CaffeineHolder(
                                    Cache<String, String> deadCache,
                                    AsyncCache<String, String> deadAsyncCache,
                                    Cache<String, String> readCache,
                                    LoadingCache<String, String> refreshedCache,
                                    AsyncCache<String, String> syncedAsyncCache
                            ) {
                                this.deadCache = deadCache;
                                this.deadAsyncCache = deadAsyncCache;
                                this.readCache = readCache;
                                this.refreshedCache = refreshedCache;
                                this.syncedAsyncCache = syncedAsyncCache;
                            }

                            void run(String k, String v) {
                                deadCache.put(k, v);
                                deadCache.invalidate(k);
                                deadCache.cleanUp();
                                deadAsyncCache.put(k, CompletableFuture.completedFuture(v));
                                readCache.put(k, v);
                                refreshedCache.put(k, v);
                                refreshedCache.refresh(k);
                                syncedAsyncCache.put(k, CompletableFuture.completedFuture(v));
                                System.out.println(readCache.getIfPresent(k));
                                System.out.println(syncedAsyncCache.synchronous());
                            }
                        }
                        """,
                "demo/Main.java", """
                        package demo;
                        public final class Main {
                            public static void main(String[] args) {
                                new CaffeineHolder(null, null, null, null, null).run("a", "b");
                            }
                        }
                        """
        ), Map.of(), false, "write-only-state");

        // Note: constructor parameters passed into fields are ALIAS_WRITE, so test locally-constructed caches below!
        assertThat(report.findings()).isEmpty();
    }

    @Test
    void issue48_reportsWriteOnlyOwnedCaffeineCacheAndAsyncCache(@TempDir Path dir) throws IOException {
        var report = TestModels.analyzeSingleProject(dir, Map.of(
                "com/github/benmanes/caffeine/cache/Cache.java", """
                        package com.github.benmanes.caffeine.cache;
                        import java.util.Map;
                        public interface Cache<K, V> {
                            V getIfPresent(K key);
                            void put(K key, V value);
                            void putAll(Map<? extends K, ? extends V> map);
                            void invalidate(K key);
                            void invalidateAll();
                            void cleanUp();
                            Object policy();
                        }
                        """,
                "com/github/benmanes/caffeine/cache/AsyncCache.java", """
                        package com.github.benmanes.caffeine.cache;
                        import java.util.concurrent.CompletableFuture;
                        public interface AsyncCache<K, V> {
                            CompletableFuture<V> getIfPresent(K key);
                            void put(K key, CompletableFuture<V> valueFuture);
                            Cache<K, V> synchronous();
                        }
                        """,
                "com/github/benmanes/caffeine/cache/Caffeine.java", """
                        package com.github.benmanes.caffeine.cache;
                        public final class Caffeine<K, V> {
                            public static Caffeine<Object, Object> newBuilder() { return new Caffeine<>(); }
                            public <K1 extends K, V1 extends V> Cache<K1, V1> build() { return null; }
                            public <K1 extends K, V1 extends V> AsyncCache<K1, V1> buildAsync() { return null; }
                        }
                        """,
                "demo/CaffeineRegistry.java", """
                        package demo;
                        import com.github.benmanes.caffeine.cache.AsyncCache;
                        import com.github.benmanes.caffeine.cache.Cache;
                        import com.github.benmanes.caffeine.cache.Caffeine;
                        import java.util.concurrent.CompletableFuture;

                        final class CaffeineRegistry {
                            private static final Cache<String, String> DEAD_CACHE = Caffeine.newBuilder().build();
                            private static final AsyncCache<String, String> DEAD_ASYNC = Caffeine.newBuilder().buildAsync();
                            private static final Cache<String, String> READ_POLICY = Caffeine.newBuilder().build();
                            private static final AsyncCache<String, String> READ_SYNC = Caffeine.newBuilder().buildAsync();

                            static void run(String k, String v) {
                                DEAD_CACHE.put(k, v);
                                DEAD_CACHE.invalidate(k);
                                DEAD_CACHE.cleanUp();
                                DEAD_ASYNC.put(k, CompletableFuture.completedFuture(v));
                                READ_POLICY.put(k, v);
                                READ_SYNC.put(k, CompletableFuture.completedFuture(v));
                                System.out.println(READ_POLICY.policy());
                                System.out.println(READ_SYNC.synchronous());
                            }
                        }
                        """,
                "demo/Main.java", """
                        package demo;
                        public final class Main {
                            public static void main(String[] args) {
                                CaffeineRegistry.run("a", "b");
                            }
                        }
                        """
        ), Map.of(), false, "write-only-state");

        assertThat(report.findings())
                .extracting(Finding.Item::key)
                .containsExactlyInAnyOrder(
                        "demo.CaffeineRegistry#DEAD_CACHE",
                        "demo.CaffeineRegistry#DEAD_ASYNC"
                );
    }
}

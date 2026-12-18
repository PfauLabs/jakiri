package io.pfaulabs.jakiri.core;

import io.pfaulabs.deslop.jvm.model.FqMatcher;
import io.pfaulabs.deslop.jvm.model.LibraryModels;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.ParamFact;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;

/**
 * Matches direct and meta-annotations against {@link LibraryModels} rules and caches transitive
 * project-defined meta-annotation closures.
 */
@RequiredArgsConstructor
final class AnnotationMatcher {
    private static final FqMatcher DIAGNOSTIC_IGNORED_ANNOTATIONS = FqMatcher.compile(Set.of(
            "java.lang.*",
            "javax.annotation.Nullable",
            "javax.annotation.Nonnull",
            "javax.annotation.CheckForNull",
            "jakarta.annotation.Nullable",
            "jakarta.annotation.Nonnull",
            "org.jspecify.annotations.*",
            "org.jetbrains.annotations.*",
            "edu.umd.cs.findbugs.annotations.*",
            "org.checkerframework.*",
            "com.google.errorprone.annotations.*",
            "lombok.*",
            "org.springframework.lang.*",
            "jakarta.validation.constraints.*",
            "javax.validation.constraints.*",
            "io.swagger.*",
            "io.micrometer.core.annotation.*",
            "io.micrometer.observation.annotation.*",
            "io.opentelemetry.instrumentation.annotations.*",
            "org.springframework.transaction.annotation.*",
            "org.springframework.cache.annotation.*",
            "org.springframework.security.access.*"));

    private static final Set<String> DIAGNOSTIC_IGNORED_SIMPLE_NAMES = Set.of(
            "Override",
            "Deprecated",
            "SuppressWarnings",
            "SafeVarargs",
            "FunctionalInterface",
            "Nullable",
            "NonNull",
            "Nonnull",
            "NotNull",
            "CheckForNull",
            "VisibleForTesting",
            "Beta");

    private final LibraryModels models;
    private final Map<String, DeclEntry> declsByKey;
    private final Map<String, Set<String>> projectMetaCache = new HashMap<>();

    boolean hasMatchingAnnotation(DeclFact d, Set<String> targets) {
        if (targets.isEmpty() || d.annotations().isEmpty()) {
            return false;
        }
        for (var a : d.annotations()) {
            if (annotationMatchesAny(a, targets)) {
                return true;
            }
        }
        return false;
    }

    boolean hasMatchingAnnotation(DeclFact d, FqMatcher matcher) {
        if (matcher.isEmpty() || d.annotations().isEmpty()) {
            return false;
        }
        for (var a : d.annotations()) {
            if (annotationMatchesAny(a, matcher)) {
                return true;
            }
        }
        return false;
    }

    boolean annotationMatchesAny(AnnotationFact a, Set<String> targets) {
        return targets.contains(a.fqName())
                || matchesMeta(List.of(a.fqName()), a.metaAnnotationFqNames(), targets::contains);
    }

    boolean annotationMatchesAny(AnnotationFact a, FqMatcher matcher) {
        return matcher.matches(a.fqName())
                || matchesMeta(List.of(a.fqName()), a.metaAnnotationFqNames(), matcher::matches);
    }

    boolean hasMatchingParamAnnotation(ParamFact p, Set<String> targets) {
        if (targets.isEmpty() || p.annotationFqNames().isEmpty()) {
            return false;
        }
        for (var fq : p.annotationFqNames()) {
            if (targets.contains(fq)) {
                return true;
            }
        }
        return matchesMeta(p.annotationFqNames(), p.metaAnnotationFqNames(), targets::contains);
    }

    List<String> customAnnotations(DeclFact d) {
        if (d.annotations().isEmpty()) {
            return List.of();
        }
        var entryAnnotations = models.roots().entryAnnotations();
        var instantiatedAnnotations = models.roots().instantiatedAnnotations();
        var proxyAnnotations = models.reflection().proxyTypeAnnotations();
        var found = new TreeSet<String>();
        for (var a : d.annotations()) {
            var fq = a.fqName();
            if (fq != null
                    && !fq.isEmpty()
                    && !DIAGNOSTIC_IGNORED_ANNOTATIONS.matches(fq)
                    && !DIAGNOSTIC_IGNORED_SIMPLE_NAMES.contains(Program.simpleName(fq))
                    && (entryAnnotations.isEmpty() || !annotationMatchesAny(a, entryAnnotations))
                    && (instantiatedAnnotations.isEmpty() || !annotationMatchesAny(a, instantiatedAnnotations))
                    && (proxyAnnotations.isEmpty() || !annotationMatchesAny(a, proxyAnnotations))) {
                found.add(fq);
            }
        }
        return List.copyOf(found);
    }

    Set<String> projectMetaClosure(String startFq) {
        var cached = projectMetaCache.get(startFq);
        if (cached != null) {
            return cached;
        }
        var declEntry = declsByKey.get(startFq);
        if (declEntry == null
                || declEntry.decl().kind() != DeclKind.ANNOTATION
                || declEntry.decl().annotations().isEmpty()) {
            var single = Set.of(startFq);
            projectMetaCache.put(startFq, single);
            return single;
        }
        var visited = new HashSet<String>();
        var queue = new ArrayDeque<String>();
        visited.add(startFq);
        queue.add(startFq);
        while (!queue.isEmpty()) {
            var cur = queue.poll();
            var entry = declsByKey.get(cur);
            if (entry == null || entry.decl().kind() != DeclKind.ANNOTATION) {
                continue;
            }
            for (var meta : entry.decl().annotations()) {
                var mfq = meta.fqName();
                if (!mfq.startsWith("java.lang.annotation.") && visited.add(mfq)) {
                    queue.add(mfq);
                }
            }
        }
        var result = Collections.unmodifiableSet(visited);
        projectMetaCache.put(startFq, result);
        return result;
    }

    private boolean matchesMeta(List<String> directFqs, List<String> metaFqs, Predicate<String> matcher) {
        return switch (models.metaAnnotationMode()) {
            case OFF -> false;
            case ALL -> {
                for (var meta : metaFqs) {
                    if (matcher.test(meta)) {
                        yield true;
                    }
                }
                yield false;
            }
            case PROJECT -> {
                for (var fq : directFqs) {
                    for (var resolved : projectMetaClosure(fq)) {
                        if (matcher.test(resolved)) {
                            yield true;
                        }
                    }
                }
                yield false;
            }
        };
    }
}

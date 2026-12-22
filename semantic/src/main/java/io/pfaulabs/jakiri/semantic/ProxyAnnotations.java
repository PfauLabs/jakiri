package io.pfaulabs.jakiri.semantic;

import java.util.Set;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import lombok.experimental.UtilityClass;

/** Spring annotations that a proxy around the bean carries out, so that a call on {@code this} passes them by. */
@UtilityClass
public final class ProxyAnnotations {
    public static final Set<String> SPRING = Set.of(
            "org.springframework.cache.annotation.CacheEvict",
            "org.springframework.cache.annotation.CachePut",
            "org.springframework.cache.annotation.Cacheable",
            "org.springframework.retry.annotation.Retryable",
            "org.springframework.scheduling.annotation.Async",
            "org.springframework.transaction.annotation.Transactional");

    static boolean isProxied(ExecutableElement method) {
        for (var annotation : method.getAnnotationMirrors()) {
            if (annotation.getAnnotationType().asElement() instanceof TypeElement type
                    && SPRING.contains(type.getQualifiedName().toString())) {
                return true;
            }
        }
        return false;
    }
}

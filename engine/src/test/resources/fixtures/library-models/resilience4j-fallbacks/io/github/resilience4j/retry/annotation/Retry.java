package io.github.resilience4j.retry.annotation;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
public @interface Retry {
    String name();

    String fallbackMethod() default "";
}

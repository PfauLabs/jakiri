package io.github.resilience4j.circuitbreaker.annotation;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
public @interface CircuitBreaker {
    String name();

    String fallbackMethod() default "";
}

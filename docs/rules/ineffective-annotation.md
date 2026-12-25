# ineffective-annotation

**Profile:** experimental · **Severity:** error · **Category:** Dead & hollow layers

A Spring annotation that never takes effect. `@Transactional`, `@Async`, `@Cacheable`, `@CachePut`, `@CacheEvict`, `@Retryable`, `@PreAuthorize` and `@Secured` work in a proxy around the bean, so they do nothing on a method that production code only calls on `this`. `@Scheduled`, `@Async`, `@Cacheable`, `@Retryable` and `@PreAuthorize` do nothing in an application where no class has the matching `@Enable...`. For `@PreAuthorize` that means that everyone gets in.

```text
error[ineffective-annotation]: `@Transactional` on `com.example.RecurringService.runDue` never takes effect: production code calls it only on `this`
   --> src/main/java/com/example/RecurringService.java:144:16
    |
144 |     public int runDue(Long householdId, LocalDate today) {
    |                ^^^^^^
   = evidence: 1 production call(s), all from inside the class: src/main/java/com/example/RecurringService.java:127:26
   = evidence: Spring applies `@Transactional` in a proxy around the bean, and a call on `this` does not pass through it
   = fix: move `runDue` to another bean and call it there, or drop `@Transactional` if it is not needed
   = legit if: the class is woven by AspectJ, or something jakiri cannot see calls the method through the bean — suppress with `// jakiri-ignore[ineffective-annotation]: <reason>`
```

## Fix

Move the method to another bean and call it there, or drop the annotation if it is not needed. For a missing enabler, add `@EnableScheduling`, `@EnableAsync`, `@EnableCaching`, `@EnableRetry` or `@EnableMethodSecurity` to a configuration class.

## When it stays silent

- Another class, a framework or a method reference calls the method.
- Every caller already runs under the same annotation, unless the method asks for `REQUIRES_NEW` or `NESTED`; `SUPPORTS`, `NOT_SUPPORTED` and `NEVER` are left alone.
- The build uses `AdviceMode.ASPECTJ`.
- For enablers: an application or a module it is built from declares it, imports XML configuration, or uses a library that turns it on itself (Spring Session, Spring Modulith, Spring Integration, Spring Cloud).
- The annotations of Quarkus, Micronaut and Jakarta, which intercept calls on `this` or need no enabler.

## Suppression

```java
// jakiri-ignore[ineffective-annotation]: called through the bean by the Groovy console
@Transactional
public int runDue(Long householdId, LocalDate today) { ... }
```

Also supports `// jakiri-ignore-file[ineffective-annotation]: <reason>` and `@SuppressWarnings("jakiri:ineffective-annotation")` with an adjacent `// <reason>` comment.

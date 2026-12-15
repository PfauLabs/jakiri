# pass-through

**Profile:** experimental · **Severity:** error · **Category:** Hollow layers

Method that forwards its arguments unchanged to another method.

Flags internal methods whose body is a single call delegating all parameters verbatim in the same order with the same return type, adding no validation, translation, logging, synchronization, or framework behavior.

```text
error[pass-through]: method `com.example.UserFacade.findById` only forwards its arguments unchanged to `UserRepository.findById`
 --> src/main/java/com/example/UserFacade.java:10:17
  |
10 |     public User findById(long id) {
  |                 ^^^^^^^^
  = evidence: body is a single call to `UserRepository.findById` with identical parameter order and return type
  = evidence: adds no validation, translation, synchronization, or framework annotation
  = fix: call `UserRepository.findById` directly at call sites and delete `findById`
  = legit if: this wrapper is an intentional facade or future extension point — suppress with `// jakiri-ignore[pass-through]: <reason>`
```

## When it stays silent

- Published library APIs and cross-module facades.
- `@Override` methods, constructors, record accessors, `synchronized` methods, and methods carrying behavioral, DI, or lifecycle framework annotations (`@Bean`, `@Produces`, `@Provides`, `@PostConstruct`, `@PreDestroy`, `@Transactional`, `@Cacheable`, `@Async`, `@PreAuthorize`, `@Retryable`, `@CircuitBreaker`).
- Visibility-widening wrappers exposing a narrower (`private` / package-private) helper.
- Domain-named encapsulations around `java.*` / `javax.*` operations (e.g. `isEmpty()` wrapped as `isDelete()`).
- Methods referenced as method references (`Foo::bar`).

## When the finding is wrong

```java
// jakiri-ignore[pass-through]: stable entry point shielding callers from repo refactor
public User findById(long id) { return repo.findById(id); }
```

Use `// jakiri-ignore-file[pass-through]: <reason>` to suppress the rule for an entire file.

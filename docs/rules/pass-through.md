# pass-through

**Profile:** experimental · **Severity:** error · **Category:** Hollow layers

Internal method whose body is a single call forwarding all parameters unchanged in the same order with the same return type.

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

## Fix

Call the target method directly at call sites and delete the wrapper.

## When it stays silent

- Published library APIs and cross-module facades.
- `@Override` methods, constructors, record accessors, `synchronized` methods, and methods with behavioral/DI/lifecycle annotations (`@Bean`, `@Produces`, `@Provides`, `@PostConstruct`, `@PreDestroy`, `@Transactional`, `@Cacheable`, `@Async`, `@PreAuthorize`, `@Retryable`, `@CircuitBreaker`).
- Visibility-widening wrappers around a narrower (`private`/package-private) helper, cross-package `protected` visibility bridges, and encapsulated field delegations (including cross-package bridges over package-private fields and domain-named 0-arg delegates on multi-field classes).
- Domain-named wrappers around external/JDK operations (e.g. `isDelete()` calling `isEmpty()`) and wrappers forwarding to restricted JDK internal APIs (`sun.*`, `jdk.internal.*`, `com.sun.*`).
- Methods referenced as method references (`Foo::bar`).

## Suppression

```java
// jakiri-ignore[pass-through]: stable entry point shielding callers from repo refactor
public User findById(long id) { return repo.findById(id); }
```

Also supports `// jakiri-ignore-file[pass-through]: <reason>` and `@SuppressWarnings("jakiri:pass-through")` with an adjacent `// <reason>` comment.

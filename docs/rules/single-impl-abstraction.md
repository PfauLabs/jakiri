# single-impl-abstraction

**Profile:** experimental · **Severity:** warning · **Category:** Hollow layers

Internal interface or abstract class with exactly one concrete implementation across all modules and tests.

```text
warning[single-impl-abstraction]: interface `com.example.OrderService` has only one implementation (`com.example.OrderServiceImpl`)
 --> src/main/java/com/example/OrderService.java:3:18
  |
3 | public interface OrderService {
  |                  ^^^^^^^^^^^^
  = evidence: sole implementation across all modules and tests: `com.example.OrderServiceImpl`
  = evidence: not part of a published API and not mocked in tests
  = fix: inline `OrderService` into `OrderServiceImpl` and depend on the concrete class directly
  = legit if: this seam exists for an external plugin, JDK dynamic proxy, or planned second implementation — suppress with `// jakiri-ignore[single-impl-abstraction]: <reason>`
```

## Fix

Delete the interface/abstract class and depend on the concrete implementation directly.

## When it stays silent

- Published library APIs and types used by `--exclude`d modules.
- Abstractions with 0 implementations (Spring Data/Feign/Retrofit/MyBatis proxy interfaces) or 2+ implementations (including test fakes).
- Types mocked in tests (`Mockito.mock`, `@Mock`, `@Spy`, `@MockBean`, `@MockitoBean`, `Proxy.newProxyInstance`).
- `@FunctionalInterface` and SAM interfaces used as lambda targets.
- Cross-module dependency-inversion ports (interface in one Gradle module, sole implementation in another).
- Framework-annotated abstractions, `ServiceLoader` SPIs, and generated code.

## Suppression

```java
// jakiri-ignore[single-impl-abstraction]: JDK proxy boundary required for AOP weaving
public interface PaymentGateway { ... }
```

Also supports `// jakiri-ignore-file[single-impl-abstraction]: <reason>` and `@SuppressWarnings("jakiri:single-impl-abstraction")` with an adjacent `// <reason>` comment.

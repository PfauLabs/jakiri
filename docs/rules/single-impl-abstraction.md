# single-impl-abstraction

**Profile:** experimental · **Severity:** warning · **Category:** Hollow layers

Internal interface or abstract class with only a single implementation.

Coding agents routinely generate `FooService` alongside a single `FooServiceImpl` out of habit. When an internal interface or abstract class has exactly one concrete implementation across every module and test in the build, the extra layer adds indirection and doubles navigation without providing polymorphism.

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

## When it stays silent

- Published library APIs and types used by `--exclude`d modules.
- Interfaces with 0 implementations (e.g. Spring Data repositories, Feign/Retrofit/MyBatis proxy interfaces) or 2+ implementations (including test fakes).
- Types mocked in tests via `Mockito.mock(...)`, `@Mock`, `@Spy`, `@MockBean`, `@MockitoBean`, or `Proxy.newProxyInstance`.
- `@FunctionalInterface` or single-abstract-method interfaces used as lambda targets.
- Cross-module dependency-inversion ports (interface in one Gradle module, sole implementation in another).
- Framework-annotated abstractions, `ServiceLoader` SPIs, and generated code.

## When the finding is wrong

```java
// jakiri-ignore[single-impl-abstraction]: JDK proxy boundary required for AOP weaving
public interface PaymentGateway { ... }
```

Use `// jakiri-ignore-file[single-impl-abstraction]: <reason>` to suppress the rule for an entire file.

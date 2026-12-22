# test-without-subject

**Profile:** experimental · **Severity:** error · **Category:** Tests

Tests that never reach production code: they check a private copy of the logic, a constant or nothing, so they stay green whatever happens to the code they are named after. Reported once per test class.

```text
error[test-without-subject]: none of the 2 test(s) in `PrefixTest` reaches production code
  --> src/test/java/com/example/PrefixTest.java:11:10
   |
11 |     void findsPrefix() {
   |          ^^^^^^^^^^^
   = evidence: tests that cannot fail when production code breaks: `findsPrefix` at src/test/java/com/example/PrefixTest.java:11:10, `noPrefix` at src/test/java/com/example/PrefixTest.java:16:10
   = evidence: followed through test helpers, fields, supertypes and lifecycle methods; all they call is test code, the JDK and testing tools
   = fix: call the production code the test is named after instead of a copy of it, or delete the test
   = legit if: the test checks the JDK or a tool on purpose — suppress with `// jakiri-ignore[test-without-subject]: <reason>`
```

## Fix

Call the production code the test is named after instead of a copy of it, or delete the test.

## When it stays silent

- The test reaches a production declaration through any chain of helpers, fields, supertypes, lifecycle methods or `@MethodSource`.
- It calls a library other than the JDK and testing tools (JUnit, TestNG, AssertJ, Hamcrest, Mockito, Truth), or JDK parts that reach files, classes or processes by name, locks or timers: it may be about those.
- A runner or extension wires it (`@ExtendWith`, `@RunWith`, `@SpringBootTest`); `MockitoExtension` alone does not count.
- It checks a helper that other tests rely on, or a class of the test tree (`LaneSourceTest` for `LaneSource`).
- The test is disabled, abstract, or input for another test, and in modules without production code.

## Suppression

```java
// jakiri-ignore[test-without-subject]: pins the rounding of BigDecimal on the CI JDK
class RoundingTest { ... }
```

Also supports `// jakiri-ignore-file[test-without-subject]: <reason>` and `@SuppressWarnings("jakiri:test-without-subject")` with an adjacent `// <reason>` comment.

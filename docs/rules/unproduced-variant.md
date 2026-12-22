# unproduced-variant

**Profile:** experimental · **Severity:** warning · **Category:** Dead code

An enum constant, class or record that production code checks for (`case X`, `== X`, `instanceof X`, `catch (X e)`, `@ExceptionHandler(X.class)`) and never produces. The branch reads like supported behavior and cannot run; sometimes the code that should have produced the value was lost. [`unwired-code`](unwired-code.md) counts the check as a use.

```text
warning[unproduced-variant]: production code checks for `Status.SKIPPED` but never produces it
 --> src/main/java/com/example/Status.java:3:28
  |
3 | enum Status { DONE, FAILED, SKIPPED }
  |                             ^^^^^^^
   = evidence: 1 check(s) that cannot succeed: src/main/java/com/example/Main.java:9:18
   = evidence: nothing produces `Status.SKIPPED`, tests included
   = fix: produce `Status.SKIPPED` where it was meant to come from, or remove it with the branches that handle it
   = legit if: code jakiri cannot see produces it (reflection, a deserializer, another build) — suppress with `// jakiri-ignore[unproduced-variant]: <reason>`
```

## Fix

Produce the value where it was meant to come from, or remove it with the branches that handle it.

## When it stays silent

- Reachable production code mentions the constant other than in a check, or creates the class or a subclass.
- The enum is enumerated or parsed: `values()`, `valueOf()`, `EnumSet.allOf(X.class)`.
- Code outside the build may create the value: the type is annotated for a serializer, an ORM or configuration, handed over as `X.class` or as a type argument of a library type (`TypeReference<X>`), or held by a type that is.
- Methods a framework calls take or return it.
- Published API, and checks in the type's own `equals`.
- Every object that makes the check starts out with the value.

Producers in tests or in dead code do not count; the evidence names them.

## Suppression

```java
enum Status {
    // jakiri-ignore[unproduced-variant]: the server sends it from version 4 on
    SKIPPED
}
```

Also supports `// jakiri-ignore-file[unproduced-variant]: <reason>` and `@SuppressWarnings("jakiri:unproduced-variant")` with an adjacent `// <reason>` comment.

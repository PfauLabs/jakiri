# impossible-condition

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A condition that comes out the same way each time, so that one of its branches never runs. Often the condition was meant to test something else, or a method that it relies on does not do its job yet.

jakiri knows what the code has checked before, and what the methods of the project return. Conditions about null are left to NullAway.

```text
warning[impossible-condition]: this condition is never true
 --> src/main/java/com/example/CircuitBreaker.java:417:13
   = evidence: `slowDelta` is always 0 here
   = fix: check whether the condition was meant to test something else; if not, remove it with the code that never runs
   = legit if: the condition guards against a later change of the code — suppress with `// jakiri-ignore[impossible-condition]: <reason>`
```

## Fix

In this example `slowDelta()` still had the body `return 0;`, so the breaker never counted slow calls. The condition was right and the method was not.

## When it stays silent

- The condition is a constant, a flag in a local variable such as `var isDebug = true`, or that of an `assert`.
- The condition is always true and spells out the last case that is left: `if (n > 0) … else if (n == 0) …`.
- The condition is the needless half of `i < 0 || i >= size`, a loop condition where the loop always ends in another way, or an `instanceof` that always holds.
- Another thread or code outside of the project may change what the condition tests.

## Suppression

```java
// jakiri-ignore[impossible-condition]: the native method may return more codes later
if (result >= 0) {
```

Also supports `// jakiri-ignore-file[impossible-condition]: <reason>` and `@SuppressWarnings("jakiri:impossible-condition")` with an adjacent `// <reason>` comment.

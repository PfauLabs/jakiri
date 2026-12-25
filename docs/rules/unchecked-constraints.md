# unchecked-constraints

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A request body whose class has constraints such as `@NotNull` or `@Size`, without `@Valid` on the parameter. The framework then ignores the constraints without a word, and every request gets through.

```text
warning[unchecked-constraints]: nothing checks the constraints of `order`, since `@Valid` is missing
 --> src/main/java/com/example/Orders.java:22:27
   = evidence: `@NotNull` on `product` has no effect here (src/main/java/com/example/Order.java:11:24)
   = evidence: a request that breaks it gets through to the code
   = fix: write `@Valid` before the parameter
   = legit if: something else checks the object — suppress with `// jakiri-ignore[unchecked-constraints]: <reason>`
```

## Fix

```java
public String create(@Valid @RequestBody Order order) {
```

**Autofix:** `jakiri fix` adds `@Valid` and its import.

## When it stays silent

- The handler, or a method that it calls, runs a validator.

## Suppression

```java
// jakiri-ignore[unchecked-constraints]: the service checks it
public String create(@RequestBody Order order) {
```

Also supports `// jakiri-ignore-file[unchecked-constraints]: <reason>` and `@SuppressWarnings("jakiri:unchecked-constraints")` with an adjacent `// <reason>` comment.

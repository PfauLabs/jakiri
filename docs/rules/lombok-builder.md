# lombok-builder

**Profile:** lombok · **Severity:** info · **Category:** Lombok

Hand-written nested `static` `*Builder` classes mirroring enclosing class fields with fluent setters and `build()` in Lombok-enabled modules. Because severity is `info`, findings are reported without failing the exit code.

```text
info[lombok-builder]: hand-written builder `Request.Builder` can be replaced with Lombok `@Builder`
 --> src/main/java/com/example/Request.java:18:25
  |
18 |     public static class Builder {
   |                         ^^^^^^^
   = evidence: 3 field(s) mirroring `Request`, 3 fluent mutator(s), and `build()`
   = evidence: Lombok is present on this unit's annotation processor path
   = fix: annotate `Request` with `@Builder` and remove nested class `Builder`
   = legit if: the builder has custom validation, staged/typed builder steps, or non-standard API — suppress with `// jakiri-ignore[lombok-builder]: <reason>`
```

## Fix

Annotate the enclosing class with `@Builder` and remove the hand-written nested builder class.

## When it stays silent

- Modules without Lombok on the annotation processor path.
- Enclosing classes already annotated with `@Builder` or `@SuperBuilder`.
- Builders that do not mirror at least 2 enclosing fields with at least 2 fluent mutators and a 0-arg `build()` method returning the enclosing type.

## Suppression

```java
// jakiri-ignore[lombok-builder]: staged builder API enforces required fields at compile time
public static class Builder { ... }
```

Also supports `// jakiri-ignore-file[lombok-builder]: <reason>` and `@SuppressWarnings("jakiri:lombok-builder")` with an adjacent `// <reason>` comment.

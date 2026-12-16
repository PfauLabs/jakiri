# package-cycle

**Profile:** architecture · **Severity:** warning · **Category:** Architecture

Circular dependency between two or more production packages across the build, detected via Tarjan's strongly connected components.

```text
warning[package-cycle]: package cycle across 2 packages: com.example.a <-> com.example.b
 --> src/main/java/com/example/a/Alpha.java:5:1
  |
5 |     private final Beta beta;
  | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
  = evidence: `com.example.a` -> `com.example.b` (src/main/java/com/example/a/Alpha.java:5)
  = evidence: `com.example.b` -> `com.example.a` (src/main/java/com/example/b/Beta.java:5)
  = fix: break the cycle by moving shared types into a lower-level package or inverting one dependency
  = legit if: these packages are intentionally mutually recursive — suppress with `// jakiri-ignore[package-cycle]: <reason>`
```

## Fix

Move shared types into a lower-level package or invert one dependency behind an interface.

## When it stays silent

- Test source sets and generated files.
- External library dependencies (`java.*`, `javax.*`, `jakarta.*`, third-party JARs).

## Suppression

```java
// jakiri-ignore[package-cycle]: AST nodes and visitors are mutually recursive by design
```

Also supports `// jakiri-ignore-file[package-cycle]: <reason>`.

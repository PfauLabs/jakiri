# package-cycle

**Profile:** architecture · **Severity:** warning · **Category:** Architecture

Circular dependency cycle between production packages.

Uses Tarjan's strongly connected components algorithm over production package references across all modules. Reports each cycle of two or more packages with concrete cross-package edge locations.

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

## When it stays silent

- Test source sets and generated files.
- Dependencies on external libraries (`java.*`, `javax.*`, `jakarta.*`, third-party JARs).

## When the finding is wrong

```java
// jakiri-ignore[package-cycle]: AST nodes and visitors are mutually recursive by design
```

Use `// jakiri-ignore-file[package-cycle]: <reason>` to suppress the rule for an entire file.

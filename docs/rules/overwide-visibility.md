# overwide-visibility

**Profile:** architecture · **Severity:** warning · **Category:** Architecture · **Precision:** 0.97 (39 TP / 1 FP, 95% CI [0.87, 1.00] across 6 corpus repos)

Public declaration in a closed-world module only used within its own package or class.

Flags live `public` types, methods, constructors, and fields in non-published modules (or unexported JPMS packages) when every reference across the entire build—tests included—stays inside the declaration's own package (can be package-private) or inside its enclosing class (can be `private`).

```text
warning[overwide-visibility]: `com.example.internal.ScoreCalculator.scale` is `public`, but only its enclosing class uses it
 --> src/main/java/com/example/internal/ScoreCalculator.java:10:16
  |
10 |     public int scale(int raw) {
  |                ^^^^^
  = evidence: not part of a published API or JPMS exported package
  = evidence: all 1 reference(s) stay inside its enclosing class (first at src/main/java/com/example/internal/ScoreCalculator.java:5:16)
  = fix: narrow `scale` to `private`, and widen it again if another package needs it
  = legit if: external callers or reflection access `com.example.internal.ScoreCalculator.scale` across packages — suppress with `// jakiri-ignore[overwide-visibility]: <reason>`
```

## Fixing automatically

`jakiri fix` mechanically narrows `public` to `private` or removes `public` (package-private), verifies the build with `javac` in memory, and bisects out any change that breaks compilation.

## When it stays silent

- Published library APIs (`maven-publish`, `java-gradle-plugin`, `vanniktech`, `plugin-publish`) unless hidden behind unexported packages in `module-info.java`.
- Entry points (`main`, SPI providers, `AndroidManifest`, framework-annotated classes/members, cross-language Kotlin/Groovy/Scala references).
- `@Override` methods, `abstract`/`native` methods, interface members, record components, enum constants, and standard `Object`/serialization methods.
- Types exposed in the signatures (return type, parameters, fields, supertypes) of declarations used across packages.
- Unused declarations (handled by `unwired-code`).

## When the finding is wrong

```java
// jakiri-ignore[overwide-visibility]: accessed reflectively by template engine
public int scale(int raw) { ... }
```

Use `// jakiri-ignore-file[overwide-visibility]: <reason>` to suppress the rule for an entire file.

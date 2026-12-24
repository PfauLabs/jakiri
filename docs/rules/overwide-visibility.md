# overwide-visibility

**Profile:** architecture · **Severity:** warning · **Category:** Architecture · **Precision:** 0.97 (39/40, 95% CI [0.87, 1.00]) · **Autofix:** yes

Live `public` types, methods, constructors, and fields in closed-world modules (or unexported JPMS packages) referenced only within their own package or enclosing class, tests included.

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

## Fix

Narrow the declaration to `private` or package-private (remove `public`).

**Autofix:** `jakiri fix` rewrites `public` to `private` or removes `public`, verifying with `javac` in memory and bisecting out any breaking edit.

## When it stays silent

- Published library APIs (`maven-publish`, `ivy-publish`, `java-gradle-plugin`, `vanniktech`, `plugin-publish`, or a Maven module that is deployed), including those of modules a published one exposes, unless in an unexported JPMS package; executable Spring Boot application modules (`org.springframework.boot` with an enabled `bootJar` or `bootWar` task, without `java-library` or `java-gradle-plugin`) are treated as closed-world apps even when `maven-publish` is applied.
- Entry points (`main`, SPI providers, `AndroidManifest`, framework-annotated declarations, cross-language Kotlin/Groovy/Scala references) and `public` methods on types annotated with class-level proxy annotations (`[models.reflection] proxy_type_annotations`, such as `@Transactional`, `@Validated`, `@CacheConfig`, `@Secured`).
- `@Override`, `abstract`, `native`, interface members, record components, enum constants, and `Object`/serialization contract methods.
- Types exposed in the signatures (return, parameter, field, or supertype) of cross-package declarations.
- Unused declarations (covered by `unwired-code`).

## Suppression

```java
// jakiri-ignore[overwide-visibility]: accessed reflectively by template engine
public int scale(int raw) { ... }
```

Also supports `// jakiri-ignore-file[overwide-visibility]: <reason>` and `@SuppressWarnings("jakiri:overwide-visibility")` with an adjacent `// <reason>` comment.

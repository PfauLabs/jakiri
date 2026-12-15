# unwired-code

**Profile:** slop · **Severity:** error · **Category:** Dead code · **Precision:** 0.97 (66 TP / 2 FP, 95% CI [0.90, 0.99] across 10 corpus repos)

Declarations and clusters unreachable from any entry point or public API.

`unwired-code` computes reachability across every module and source set in the Gradle build from entry points (`main`, `application.mainClass`, Spring Boot main class, `META-INF/services/*`, `AndroidManifest.xml`, tests), framework roots (Spring, Jakarta EE, Quarkus, Micronaut, JPA, JUnit), reflection/resource references, and published library APIs (respecting JPMS `module-info.java` `exports`). Whole islands of mutually referencing helper classes that nothing live calls are reported together.

```text
error[unwired-code]: unreachable class `com.example.LegacyHelper`
 --> src/main/java/com/example/LegacyHelper.java:3:14
  |
3 | public class LegacyHelper {
  |              ^^^^^^^^^^^^
  = evidence: no path from any entry point, test, framework root, or published API reaches `com.example.LegacyHelper`
  = evidence: 0 references anywhere in the build
  = fix: delete `LegacyHelper` or wire it from a live caller
  = legit if: called via reflection, DI container, or external consumer not visible in this Gradle build — suppress with `// jakiri-ignore[unwired-code]: <reason>`
```

## Fixing automatically

`jakiri fix` deletes unreachable classes, methods, constructors, and fields along with their attached Javadoc/comments, verifies the result with `javac` (bisecting out any breaking edit), and removes files left with no declarations.

## When it stays silent

- Public (and non-final `protected`) declarations in published modules (`maven-publish`, `java-gradle-plugin`, `vanniktech`, `plugin-publish`), restricted to exported packages when `module-info.java` is present.
- Public API of modules transitively depended on by `--exclude`d modules.
- `main` methods, `META-INF/services/*` providers, classes referenced in resources/XML/YAML/string literals/`Class.forName`, and cross-language Kotlin/Groovy/Scala references.
- Framework-annotated beans/controllers/entities/lifecycle methods (while Dagger/Guice `@Inject` alone does not keep an unreferenced class alive), setters/accessors on nested `@ConfigurationProperties` / `@ConfigMapping` types, and no-arg constructors on types with framework-annotated fields.
- Methods/fields referenced by name in JUnit `@MethodSource`, `@FieldSource`, `@EnabledIf`, and `@DisabledIf` annotations across inheritance hierarchies, plus members of live `@interface` annotations.
- Private no-arg constructors on utility classes, `serialVersionUID`, JVM cache-line padding field blocks (`p0..pN` / `pad*`), standard `Object`/serialization contract methods, `@SuppressWarnings("unused")` (and Error Prone `Unused*` suppressions), and generated code.

## When the finding is wrong

```java
// jakiri-ignore[unwired-code]: loaded reflectively by external plugin host
public class DynamicHook { ... }
```

Use `// jakiri-ignore-file[unwired-code]: <reason>` to suppress the rule for an entire file.

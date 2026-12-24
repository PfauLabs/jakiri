# unwired-code

**Profile:** slop · **Severity:** error · **Category:** Dead code · **Precision:** 0.97 (66/68, 95% CI [0.90, 0.99]) · **Autofix:** yes

Production declarations and dead clusters unreachable from any entry point, test, framework root, or published API across the whole Gradle build.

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

## Fix

Delete the dead declaration or cluster, or wire it from live production code.

**Autofix:** `jakiri fix` deletes unreachable classes, methods, constructors, and fields (with attached Javadoc/comments), verifies with `javac` in memory (bisecting out any breaking edit), and removes emptied files.

## When it stays silent

- **Published API & excluded modules:** `public` (and non-final `protected`) declarations in published modules (`maven-publish`, `ivy-publish`, `java-gradle-plugin`, `vanniktech`, `plugin-publish`, or a Maven module that is deployed) and in modules those expose (Gradle `api` and `compileOnly` project dependencies, Maven `compile` and `provided` scope), restricted to exported packages when `module-info.java` is present; `public` (and non-final `protected`) members re-exported through a published subtype; and public API depended on by `--exclude`d modules. Executable Spring Boot application modules (`org.springframework.boot` with an enabled `bootJar` or `bootWar` task, without `java-library` or `java-gradle-plugin`) are still treated as closed-world apps even when `maven-publish` is applied, and so are Maven modules that `maven-shade-plugin` or `maven-assembly-plugin` packs into a runnable jar, unless a Maven Central publishing plugin is active in their build.
- **Entry points & reflection:** `main`, `application.mainClass`, Spring Boot main class, `META-INF/services/*`, `AndroidManifest.xml`, FQCNs in resources/XML/YAML/string literals/`Class.forName`, and Kotlin/Groovy/Scala references.
- **Frameworks:** full-member entry annotations (`entry_annotations`), DI-instantiated component annotations (`instantiated_annotations`, which keep the type, constructors, `@Override`, and framework-annotated members live while still checking unreferenced plain `public` methods on `@Service`/`@Component`/`@Repository`/`@Singleton` beans), member-binding annotations on live types (`binding_annotations`), entry supertypes (`entry_supertypes`), reflective member/expression attribute references (`member_ref_attributes`, `expr_ref_attributes` for SpEL `@bean.method(...)`, `#root.target.*`, `T(pkg.Type).*`) from built-in and user-configured Library Models (plus transitive meta-annotations); setters/accessors on nested `@ConfigurationProperties`/`@ConfigMapping` types; and no-arg constructors on types with framework-bound fields. Custom framework annotations can be registered in `jakiri.toml` under `[models.roots]`.
- **Tests & annotations:** JUnit `@MethodSource`, `@FieldSource`, `@EnabledIf`, and `@DisabledIf` targets across hierarchies, plus members of live `@interface` annotations.
- **Java idioms & generated code:** private no-arg constructors on utility classes, `serialVersionUID`, cache-line padding blocks (`p0..pN`/`pad*`), `Object`/serialization contract methods, `@SuppressWarnings("unused")` / Error Prone `Unused*`, and generated files.

## Suppression

```java
// jakiri-ignore[unwired-code]: loaded reflectively by external plugin host
public class DynamicHook { ... }
```

Also supports `// jakiri-ignore-file[unwired-code]: <reason>` and `@SuppressWarnings("jakiri:unwired-code")` with an adjacent `// <reason>` comment.

# skipped-test

**Profile:** experimental · **Severity:** error · **Category:** Tests

A test that never runs while the build stays green. JUnit Jupiter passes over a `@Test` method that is private, static or returns a value, and over an inner class without `@Nested`; before 5.13 it says nothing, since then it logs a warning. Maven passes over a class whose name no execution of Surefire or Failsafe selects, and over static nested classes, without a word in any version.

```text
error[skipped-test]: Maven never runs the 8 test(s) in `BuilderTest2486`: no test plugin selects a class of that name
  --> src/test/java/com/example/BuilderTest2486.java:17:14
   |
17 | public class BuilderTest2486 {
   |              ^^^^^^^^^^^^^^^
   = evidence: Surefire and Failsafe select in this module: **/Test*.java,**/*Test.java,**/*Tests.java,**/*TestCase.java except **/*$*
   = fix: rename the class, add its name to `<includes>`, or bind the Failsafe plugin if it is an integration test
   = legit if: another build, profile or engine runs it — suppress with `// jakiri-ignore[skipped-test]: <reason>`
```

## Fix

Make the method a non-private instance method that returns `void`, annotate the inner class with `@Nested`, or rename the test class to one that the build selects.

## When it stays silent

- Any execution of Surefire or Failsafe selects the class, or a GitHub workflow starts it by name (`-Dtest=NightlyFuzz`).
- The pom decides the selection in a way jakiri does not follow: a profile that configures a test plugin, `includesFile`, `%regex[...]`, a suite file, `skipTests`, or a pattern with an unresolved property. Gradle finds test classes by scanning them, so names do not matter there.
- The test or its class is disabled or waits for an environment (`@EnabledIfEnvironmentVariable`), has a `main` method, a subclass that runs, a `@RunWith` runner, or a name that says it is run by hand (`...Benchmark`, `...Manual`).
- Other test code names the class: it is input for a runner under test.
- A JUnit suite in the module selects classes itself.
- What fails loudly anyway, such as a `@MethodSource` that names a missing method, and what Error Prone reports (`JUnit4TestNotRun`).

## Suppression

```java
// jakiri-ignore[skipped-test]: started by the nightly script
class LoadIT { ... }
```

Also supports `// jakiri-ignore-file[skipped-test]: <reason>` and `@SuppressWarnings("jakiri:skipped-test")` with an adjacent `// <reason>` comment.

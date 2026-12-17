# 0001: Semantic frontend and Gradle project model

Status: accepted (2026-12-16)

## Question

jakiri needs whole-program Java semantics across every module and source set of a Gradle build:
resolved calls (overloads, constructors, method references), override chains, types and nullability
annotations, `Optional` usage, exception catch/throw structure, async contexts, annotation processor
output (including Lombok), JPMS `module-info.java`, and exact source spans.

## Alternatives

| | Frontend | Verdict |
|---|---|---|
| A | **Standalone `JavacTask` + `Trees` API (`jdk.compiler`)** + ephemeral Gradle init script | **Chosen** |
| B | `javac` compiler plugin (`-Xplugin`) injected into user's `compileJava` | Rejected |
| C | Standalone Eclipse JDT Core (`org.eclipse.jdt.core` / ECJ) | Rejected |

## Decision

- **Frontend:** Standard public `jdk.compiler` APIs (`ToolProvider.getSystemJavaCompiler()`, `JavacTask`, `Trees`, `SourcePositions`, `javax.lang.model.*`), compiled and run on **Java 21+** (`--release 21`), analyzing user projects targeting Java 8 through the host JDK version via `--release`.
- **Zero compiler dependencies:** `javac` ships with every JDK, keeping the distribution tiny and tracking new OpenJDK releases automatically.
- **In-memory topological analysis:** Units are analyzed in topological dependency order using `InMemoryFileManager`, keeping compiled `.class` bytes and JSR-269 generated `.java` files in memory so jakiri never writes into the analyzed project.
- **Annotation processors & Lombok:** Passed natively via `-processorpath` when configured (`-proc:none` otherwise). Lombok-synthesized methods are identified by synthetic/header position checks so they resolve callers without triggering findings on generated code.
- **Module boundary:** Only `:semantic` imports `com.sun.source.*`, `javax.tools.*`, and `javax.lang.model.*`. `:engine` consumes pointer-free, totally ordered `ProgramFacts`, and `:cli` is a thin argument-parsing entrypoint over `:engine`.
- **No partial results:** Any `Diagnostic.Kind.ERROR` from `javac` aborts immediately with exit code `2` (up to 30 errors printed).
- **Gradle build model:** Shared `jakiri-model.init.gradle` passed via `--init-script` from `$TMPDIR` (CLI) or applied by `JakiriPlugin` (Gradle plugin). Runs only source-generating tasks (never `compileJava`, so `-Werror` never interferes) and leaves lockfiles, build files, and the project root untouched. Maven (`pom.xml`) builds are explicitly rejected with exit `2`.

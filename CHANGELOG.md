# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.4.0] - 2026-12-17

### Added

- Declarative **Library Models** (32 built-in `models/*.toml` presets covering JDK, Spring/Web/Data/AI, Kora, Jakarta EE, Micronaut, Quarkus, Vaadin, Dagger/Guice, Hibernate, MyBatis, jOOQ/Spring JDBC/Flyway/Liquibase/BSON, Jackson, Gson/Moshi, MapStruct, Feign, Retrofit, OkHttp/Apache HttpClient, gRPC, GraphQL, Kafka/RabbitMQ/JMS/SQS/Pulsar/Temporal/Axon/Camel/Redis/Quartz, Reactor/RxJava/Mutiny/Netty/Vert.x, Micrometer/OpenTelemetry, SLF4J/Logback/Log4j/Flogger, Guava, Picocli/JCommander, Joda-Time, AWS SDK, JUnit/TestNG/Mockito/JMH/Testcontainers/ArchUnit/Cucumber, Gradle/Android, and AutoService/Error Prone/AutoValue/Immutables) replacing scattered framework hardcodes across `:semantic` and `:cli`.
- Positive allowlist root and member-binding classification (`[models.roots]` `entry_annotations`, `binding_annotations`, `entry_supertypes`) replacing the old unknown-annotation blacklist, with actionable `jakiri.toml` model hints in `unwired-code` and `write-only-state` diagnostics whenever an unrecognized custom annotation appears.
- User-extensible library models via `jakiri.toml` (`disable_models`, `[models] files = [...]`, inline `[models.*]` tables) and Gradle `jakiri { modelsFiles; disableModels; metaAnnotations }` DSL, with hybrid activation (unit-wide `reflective_serializer` / `di_container` flags match resolved Gradle `ModuleComponentIdentifier` coordinates; exact FQCN rules work across fat/shaded JARs unless disabled).
- Configurable transitive meta-annotation resolution (`meta_annotations = "all" | "project" | "off"`, default `"all"`) so custom composed annotations (e.g. `@AppService` meta-annotated with `@Service`, or `@CustomQueryMap` meta-annotated with `@SpringQueryMap`) automatically inherit matching library model semantics without invalidating the `javac` unit cache.

### Fixed

- Exempt fields of types (including superclasses, subtypes, and nested DTO fields) passed to reflectively-read parameter annotations such as Feign `@QueryMap`, Spring Cloud `@SpringQueryMap`, `@RequestBody`, `@ModelAttribute`, `@BeanParam`, and Retrofit/Micronaut payload annotations from `write-only-state` (#19).
- Match GraphQL schema fields from `*.graphql` / `*.graphqls` / `*.gql` resources by property name across all schema `type` / `interface` / `input` definitions rather than requiring the GraphQL type name to match the Java simple class name (#20).
- Forward the Gradle daemon environment to the isolated `jakiri` worker process, resolve `git.exe` case-insensitively on Windows `PATH` (with standard Git for Windows fallbacks and `JAKIRI_GIT` override), and clearly distinguish missing `git` from dirty work-tree errors in `jakiri fix` (#21).

## [0.3.2] - 2026-12-17

### Fixed

- Extract annotation-processor generated compilation units (such as MapStruct `*MapperImpl` classes) from `javac`'s final `ANALYZE` round as generated roots so calls made by generated code keep target getters, methods, and fields live instead of triggering `unwired-code` false positives and unsafe `jakiri fix` deletions (while skipping generated glue classes in `package-cycle` and `single-impl-abstraction`).
- Keep abstract zero-argument non-void accessor methods live on zero-implementation interfaces (such as Spring Data interface-based projections and Jackson interface DTOs) when the interface or its sub-interfaces are used in modules with a reflective serializer or Spring Data on the classpath.
- Keep `ConstraintValidator`, `AttributeConverter`, Jackson serializer/deserializer classes, and concrete classes referenced only via external `Class` literals (`*.class`) `public` in `overwide-visibility` so reflective instantiation (such as Hibernate Validator `HV000064`) never breaks (#14).
- Restrict `jakiri fix` blank-line cleanup to whole-line deletion seams instead of reformatting unrelated blank lines across touched files (#15).
- Scan `*.graphql` / `*.graphqls` / `*.gql` schema resources for `type`, `interface`, and `input` field definitions so reflective GraphQL property accessors (`get*`, `is*`, record accessors, and `set*` on input types) stay live in `unwired-code` (#16).

## [0.3.1] - 2026-12-17

### Changed

- Refactored `:semantic`, `:cli`, and `:jakiri-gradle-plugin` internals into smaller single-responsibility helpers, replaced mutable 1-element array hacks with `TreePredicateScanner` and dedicated scanner/state types, and adopted idiomatic `var`/Lombok across internal classes with zero behavior or performance change.

## [0.3.0] - 2026-12-17

### Added

- New `class-could-be-record` rule (`slop`, `warning`) flagging immutable data-carrier classes on Java 16+ with 0 subclasses across the build that can be replaced with a Java `record`.
- New `lombok` rule profile with 7 rules auto-gated on Lombok being present on a unit's annotation processor path: `lombok-utility-class`, `lombok-logger`, `lombok-data-class`, `lombok-constructor` (`warning`), and `lombok-accessor`, `lombok-standard-methods`, `lombok-builder` (`info`).
- New `INFO` severity (`info[...]` in cyan text, `"info"` in JSON, `"note"` in SARIF 2.1.0) that reports findings without failing the exit code when no `warning` or `error` findings are present.
- Generic `ignoreProfiles` configuration (`ignoreProfiles.add("lombok")` in `settings.gradle(.kts)`, `ignore_profiles = ["lombok"]` in `jakiri.toml`, and `--ignore-profile` on CLI/Gradle tasks).

## [0.2.2] - 2026-12-16

### Fixed

- Scan compiled non-Java sibling bytecode directories (`build/classes/{kotlin,groovy,scala}/`) via a zero-dependency streaming JVM `.class` Constant Pool reader so cross-language references, interface calls, field accesses, and subclasses/SAM lambdas in mixed-language builds no longer trigger false positives in `unused-contract-member`, `unwired-code`, `write-only-state`, `inert-config-field`, `overwide-visibility`, and `single-impl-abstraction` (#7, #8).

### Changed

- Major whole-program analysis speedup without changing diagnostics (#9): added bounded DAG-parallel `javac` compilation, ABI-hashed per-unit disk fact cache (`JAKIRI_NO_CACHE=1` to bypass), smart annotation-processor filtering with automatic `-proc:full` fallback (`JAKIRI_FULL_AP=1`), pooled `StandardJavaFileManager`s, leaf no-`generate()` bytecode eviction, incremental `JavacExtractor.Session` for `jakiri fix`, `O(1)` lookup indices in `:cli`, faster Gradle model loading (`--parallel`, compact JSON, external model cache), and `UP-TO-DATE` inputs/stamp on `jakiriCheck`.

## [0.2.1] - 2026-12-16

### Changed

- Updated repository, Homebrew tap, SARIF/docs, and Gradle Plugin Portal metadata URLs (`website` and `vcsUrl`) to `https://github.com/PfauLabs/jakiri`.

## [0.2.0] - 2026-12-16

### Changed

- Renamed the Java package, Maven group, and Gradle plugin ID from `io.github.onemorelint.jakiri` to `io.pfaulabs.jakiri`.

## [0.1.2] - 2026-12-16

### Changed

- Declared Gradle Configuration Cache and Isolated Projects compatibility in the `io.github.onemorelint.jakiri` Gradle plugin metadata (`com.gradle.plugin-publish` 2.2.1) and enabled stricter `validatePlugins` checks.
- Tightened and standardized all 19 rule documentation pages (`docs/rules/*.md`) and updated the `silent-exception` summary in `--help`.

## [0.1.1] - 2026-12-16

### Changed

- Simplified `:semantic`, `:cli`, `:engine-api`, and `:jakiri-gradle-plugin` internals: removed dead fact fields and wrapper records, unified CLI and Gradle plugin execution onto `engine-api` `Request` and `Configuration`, and consolidated shared traversal and production-file helpers.
- Improved analysis and autofix performance: avoided redundant whole-program `javac` runs in `jakiri fix` (`kept.isEmpty()` fast path and `bisectKeep` known-failure reuse), precompiled `exclude_paths` glob matchers and padding regexes, short-circuited eager AST/source scans, and preserved deterministic `TreeMap`/`TreeSet` iteration order across `Facts`, `BuildModel`, `Rules`, and `Config`.

## [0.1.0] - 2026-12-16

### Added

- Whole-program Java semantic engine built on `jdk.compiler` (`JavacTask` + `Trees` API) with topological multi-module analysis, zero external runtime dependencies, and deterministic `TreeMap`/`TreeSet` output.
- Gradle Settings plugin (`io.github.onemorelint.jakiri`) bundling the engine offline in an isolated worker with `jakiri { }` DSL, `jakiriCheck`, `jakiriFix`, Configuration Cache, and Isolated Projects support, plus Gradle model extraction via ephemeral `jakiri-model.init.gradle`.
- 19 rules across three profiles, validated on an 11-repository corpus (722 KLOC production Java, 353 hand-labeled findings):
  - **`slop` (95–100% hand-labeled precision):** `write-only-state`, `unwired-code`, `time-in-test`, `semantic-clone`.
  - **`architecture`:** `overwide-visibility` (97% precision, autofix), `package-cycle`, `long-file`, `wide-directory`.
  - **`experimental`:** `pass-through`, `pass-through-layer`, `single-impl-abstraction`, `fake-implementation`, `overwide-contract`, `unused-contract-member`, `inert-config-field`, `exception-cause-erasure`, `silent-exception`, `stringly-matched-exception`, `blocking-in-async`.
- Mechanical autofixer (`jakiriFix` / `jakiri fix`) for `unwired-code`, `write-only-state`, `overwide-contract`, `overwide-visibility`, and unused suppressions, with clean-tree guard, `--preview`/`--dry-run`, and in-memory `javac` bisection.
- Rustc-style ANSI text, JSON (`schema_version = 1`), and SARIF 2.1.0 output renderers, symbol-keyed baselines, reason-required suppressions (`// jakiri-ignore[...]`, `// jakiri-ignore-file[...]`, `@SuppressWarnings("jakiri:...")`), and `jakiri.toml` support for the standalone CLI.
- Standalone distribution (`tar.gz` / `zip`), POSIX `install.sh` with SHA-256 verification, Homebrew formula (`OneMoreLint/tap/jakiri`), and corpus evaluation scripts (`scripts/corpus/`).

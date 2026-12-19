<p align="center">
  <img src="assets/banner.png" alt="jakiri (邪切り) — Cut Java slop clean." width="900" />
</p>

<p align="center">
  <b>Whole-program Java linter for the structural bloat coding agents leave behind.</b>
</p>

<p align="center">
  <a href="https://github.com/PfauLabs/jakiri/releases/latest"><img src="https://img.shields.io/github/v/release/PfauLabs/jakiri" alt="Latest release"></a>
  <a href="https://plugins.gradle.org/plugin/io.pfaulabs.jakiri"><img src="https://img.shields.io/gradle-plugin-portal/v/io.pfaulabs.jakiri" alt="Gradle plugin"></a>
  <a href="https://github.com/PfauLabs/jakiri/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/PfauLabs/jakiri/ci.yml?label=CI" alt="CI"></a>
  <a href="#getting-started"><img src="https://img.shields.io/badge/Java%208%2B-JDK%2021%2B-2f81f7" alt="Analyzes Java 8+, runs on JDK 21+"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="MIT license"></a>
</p>

<p align="center">
  <img src="assets/demo-check.png" width="900" alt="jakiriCheck output on ClawRunr/JavaClaw showing write-only-state and semantic-clone with evidence, fix, and legit if">
</p>

`javac`, Error Prone, and Checkstyle look at one file at a time. Coding agents fail across files: unreachable helper clusters, copy-pasted logic with renamed locals, fields injected and never read, hollow wrappers, and flaky `Thread.sleep` tests.

**jakiri** (*邪切り*) reads your Gradle build model, compiles every module and test source set together with `javac`, and proves those cross-file defects deterministically — no LLM, zero runtime dependencies, byte-identical output.

## Getting started

Add the settings plugin to `settings.gradle.kts`:

```kotlin
plugins {
    id("io.pfaulabs.jakiri") version "0.5.6"
}
```

Then run it from Gradle (it also wires into `./gradlew check`):

```bash
./gradlew jakiriCheck                      # lint the entire build (all 27 rules)
./gradlew jakiriCheck --rule-profile=slop  # only the 5 highest-precision rules
./gradlew jakiriFix --preview              # preview mechanical fixes
./gradlew jakiriFix                        # apply fixes, verified with javac
```

Runs offline on **JDK 21+** and analyzes **Java 8+** builds up to the host JDK (including JPMS `module-info.java`, Multi-Release JARs, Lombok, and annotation processors). Tested with **Configuration Cache** and **Isolated Projects**.

<details>
<summary><b>Standalone CLI (optional — Homebrew, install script, flags)</b></summary>

The Gradle plugin is the recommended setup. To run `jakiri` outside Gradle:

```bash
brew install PfauLabs/tap/jakiri
# or: curl -LsSf https://github.com/PfauLabs/jakiri/releases/latest/download/install.sh | sh

jakiri check . --profile slop
jakiri check . --format json
jakiri check . --format sarif > jakiri.sarif
jakiri fix . --dry-run
```

Supports `--profile`, `--ignore-profile`, `--only`, `--ignore`, `--exclude`, `--format` (`text`, `json`, `sarif`), `--baseline`, `--write-baseline`, `--dry-run`, `--allow-dirty`, and `--color`. Exit codes: `0` clean (or info-only), `1` warning/error findings, `2` compiler or config error. Uses `JAKIRI_JAVA_HOME` / `JAVA_HOME` and strips `JAKIRI_*` before spawning Gradle.

</details>

## Features

<img align="right" width="52%" hspace="16" src="assets/demo-fix.png" alt="jakiriFix applying mechanical fixes verified in memory with javac, with a git diff">

### Mechanical fixes, verified by `javac`

`./gradlew jakiriFix` removes dead code and emptied files (`unwired-code`), private write-only fields (`write-only-state`), redundant `@Nullable` annotations (`overwide-contract`), closed-world `public` modifiers (`overwide-visibility`), and unused suppressions.

Every batch is compiled in memory with `javac` against your classpath; any breaking edit is bisected out automatically. Refuses uncommitted changes unless `--allow-dirty` is passed.

<br clear="all">

### Built for coding agents and CI

Every diagnostic carries `evidence`, a concrete `fix`, `legit_if`, a ready-to-paste `suppress` comment, and a line-free `fingerprint` — so an agent repairs the code instead of muting warnings.

Install the [Pfau Labs agent plugin](https://github.com/PfauLabs/linters-agent-plugins) once for Claude Code, Codex, and Antigravity (covers `tsuka`, `korsai`, `kotachi`, and `jakiri`):

```bash
# Claude Code
claude plugin install deslop-linters --marketplace PfauLabs/linters-agent-plugins
# Codex
codex plugin marketplace add PfauLabs/linters-agent-plugins
codex plugin add deslop-linters@deslop-linters
# Antigravity
agy plugin install https://github.com/PfauLabs/linters-agent-plugins
```

Without the plugin, add one line to your `AGENTS.md` or `CLAUDE.md`:

> After Java changes, run `./gradlew jakiriCheck` and fix what it reports (or add `// jakiri-ignore[<rule>]: <reason>` only when `legit if` holds).

### Honest about real Java builds

- **Published libraries stay safe.** Modules publishing artifacts (`maven-publish`, `java-gradle-plugin`, `vanniktech`, `plugin-publish`) keep their exported API (respecting JPMS `exports`), while internal packages and closed-world apps are checked in full.
- **Frameworks and generators are understood.** Respects Spring, Micronaut, Quarkus, Jakarta EE, JPA, Picocli, JUnit (`@MethodSource`, `@FieldSource`, `@EnabledIf`), `META-INF/services`, cross-language Kotlin/Groovy/Scala refs, and never flags generated code.
- **No partial results.** If a module doesn't compile, `jakiri` prints `javac`'s errors and aborts with exit code `2`.

## What it checks

All **27 rules** run by default (`lombok` rules activate automatically only on modules with Lombok on the annotation processor path; `info`-severity rules report without failing the build). Rules enter the **`slop`** profile only after proving **≥ 80% precision** across **≥ 30** hand-labeled findings from **≥ 3** real repositories.

| Rule (`slop`) | Precision | Autofix | Catches |
|---|---:|:---:|---|
| [`write-only-state`](docs/rules/write-only-state.md) | 100% | Yes | Fields or collections written in production and never read |
| [`unwired-code`](docs/rules/unwired-code.md) | 97% | Yes | Declarations and clusters unreachable from any entry point or public API |
| [`time-in-test`](docs/rules/time-in-test.md) | 96% | — | `Thread.sleep` (outside polling loops) and assertions against wall-clock `now()` |
| [`semantic-clone`](docs/rules/semantic-clone.md) | 95% | — | Methods with identical normalized AST and symbol resolution after renaming locals |
| [`class-could-be-record`](docs/rules/class-could-be-record.md) | — | — | Immutable data-carrier classes (Java 16+) with 0 subclasses across the build |

Plus **4 `architecture`**, **7 `lombok`**, and **11 `experimental`** rules (see every rule page under [`docs/rules/`](docs/rules/)):

| Group | Rules |
|---|---|
| **Architecture** | [`overwide-visibility`](docs/rules/overwide-visibility.md) *(autofix, 97%)* · [`package-cycle`](docs/rules/package-cycle.md) · [`long-file`](docs/rules/long-file.md) · [`wide-directory`](docs/rules/wide-directory.md) |
| **Lombok** | [`lombok-utility-class`](docs/rules/lombok-utility-class.md) · [`lombok-logger`](docs/rules/lombok-logger.md) · [`lombok-data-class`](docs/rules/lombok-data-class.md) · [`lombok-constructor`](docs/rules/lombok-constructor.md) · [`lombok-accessor`](docs/rules/lombok-accessor.md) *(info)* · [`lombok-standard-methods`](docs/rules/lombok-standard-methods.md) *(info)* · [`lombok-builder`](docs/rules/lombok-builder.md) *(info)* |
| **Hollow layers** | [`pass-through`](docs/rules/pass-through.md) · [`pass-through-layer`](docs/rules/pass-through-layer.md) · [`single-impl-abstraction`](docs/rules/single-impl-abstraction.md) · [`injected-methods`](docs/rules/injected-methods.md) · [`fake-implementation`](docs/rules/fake-implementation.md) |
| **Overwide contracts** | [`overwide-contract`](docs/rules/overwide-contract.md) *(autofix)* · [`unused-contract-member`](docs/rules/unused-contract-member.md) · [`inert-config-field`](docs/rules/inert-config-field.md) |
| **Error & async** | [`exception-cause-erasure`](docs/rules/exception-cause-erasure.md) · [`silent-exception`](docs/rules/silent-exception.md) · [`stringly-matched-exception`](docs/rules/stringly-matched-exception.md) · [`blocking-in-async`](docs/rules/blocking-in-async.md) |

## Measured on real repositories

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/corpus-signal-dark.png">
    <img src="assets/corpus-signal-light.png" width="900" alt="Corpus signal: agent-written repos average 2.88 findings/KLOC vs 1.42–1.43 for reference repos; precision 95%–100% across 353 hand-labeled findings">
  </picture>
</p>

Evaluated across **11 pinned Java + Gradle repositories** (**722 KLOC** of production Java, **353 hand-labeled findings** in [`scripts/corpus/`](scripts/corpus/)). Reproduce with `python3 scripts/corpus/run.py`.

<details>
<summary><b>Full 11-repository corpus &amp; precision tables</b></summary>

| Repository | Kind | Prod KLOC | Findings (`all`) | /KLOC | Wall time |
|---|---|---:|---:|---:|---:|
| [`kora-projects/kora`](https://github.com/kora-projects/kora) | reference-library | 115.54 | 209 | 1.81 | 13.7s |
| [`uber/NullAway`](https://github.com/uber/NullAway) | reference-library | 38.50 | 39 | 1.01 | 3.9s |
| [`junit-team/junit-framework`](https://github.com/junit-team/junit-framework) (JUnit 6) | reference-library | 96.70 | 71 | 0.73 | 11.7s |
| [`RoaringBitmap/RoaringBitmap`](https://github.com/RoaringBitmap/RoaringBitmap) | reference-library | 55.48 | 102 | 1.84 | 3.7s |
| [`LMAX-Exchange/disruptor`](https://github.com/LMAX-Exchange/disruptor) | reference-library | 15.58 | 38 | 2.44 | 2.6s |
| [`kestra-io/kestra`](https://github.com/kestra-io/kestra) | reference-app | 178.61 | 254 | 1.42 | 70.9s |
| [`ClawRunr/JavaClaw`](https://github.com/ClawRunr/JavaClaw) | agent | 11.58 | 106 | 9.15 | 7.6s |
| [`silentchainai/SILENTCHAIN`](https://github.com/silentchainai/SILENTCHAIN) | agent | 6.74 | 93 | 13.80 | 3.1s |
| [`themoah/klag`](https://github.com/themoah/klag) | agent | 7.56 | 168 | 22.22 | 21.3s |
| [`PIsberg/async-test-lib`](https://github.com/PIsberg/async-test-lib) | agent | 188.34 | 270 | 1.43 | 59.8s |
| [`apache/solr-mcp`](https://github.com/apache/solr-mcp) | agent | 7.31 | 0 | 0.00 | 5.0s |

Hand-labeled precision ([`precision.md`](scripts/corpus/results/precision.md), 95% Wilson CI):

| Rule | Profile | TP | FP | Precision | 95% CI | Repos |
|---|---|---:|---:|---:|---|---:|
| `write-only-state` | `slop` | 39 | 0 | **1.00** | `[0.91, 1.00]` | 5 |
| `unwired-code` | `slop` | 66 | 2 | **0.97** | `[0.90, 0.99]` | 10 |
| `time-in-test` | `slop` | 44 | 2 | **0.96** | `[0.85, 0.99]` | 5 |
| `semantic-clone` | `slop` | 42 | 2 | **0.95** | `[0.85, 0.99]` | 7 |
| `overwide-visibility` | `architecture` | 39 | 1 | **0.97** | `[0.87, 1.00]` | 6 |
| `pass-through` | `experimental` | 26 | 0 | **1.00** | `[0.87, 1.00]` | 8 |
| `exception-cause-erasure` | `experimental` | 20 | 0 | **1.00** | `[0.84, 1.00]` | 3 |
| `overwide-contract` | `experimental` | 6 | 0 | **1.00** | `[0.61, 1.00]` | 2 |
| `unused-contract-member` | `experimental` | 6 | 0 | **1.00** | `[0.61, 1.00]` | 3 |
| `inert-config-field` | `experimental` | 3 | 0 | **1.00** | `[0.44, 1.00]` | 1 |
| `fake-implementation` | `experimental` | 2 | 0 | **1.00** | `[0.34, 1.00]` | 1 |
| `single-impl-abstraction` | `experimental` | 7 | 1 | **0.88** | `[0.53, 0.98]` | 5 |
| `silent-exception` | `experimental` | 34 | 11 | **0.76** | `[0.61, 0.86]` | 3 |

</details>

## Configuration & suppressions

Every option is optional. Configure in `settings.gradle.kts` when you want to narrow profiles or exclude modules:

```kotlin
jakiri {
    profile.set("slop")                              // slop, architecture, lombok, experimental, or all (default)
    ignoreProfiles.add("lombok")                     // skip an entire profile (e.g. lombok or experimental)
    ignore.set(listOf("long-file", "wide-directory"))
    exclude.set(listOf(":benchmarks", ":samples"))
    excludePaths.set(listOf("**/generated/**"))
    modelsFiles.add("config/jakiri-models.toml")     // custom library/internal framework models
    disableModels.add("hibernate")                   // disable a built-in library model pack
    metaAnnotations.set("all")                       // all (default), project, or off
    maxHeapSize.set("4g")                            // isolated worker heap (default: 2g)
    rules {
        register("overwide-visibility") { enabled.set(true) }
    }
}
```

<details>
<summary><b>Groovy <code>settings.gradle</code>, <code>jakiri.toml</code> &amp; custom Library Models</b></summary>

```groovy
// settings.gradle
jakiri {
    profile = 'slop'
    ignoreProfiles = ['lombok']
    ignore = ['long-file', 'wide-directory']
    exclude = [':benchmarks', ':samples']
    excludePaths = ['**/generated/**']
    modelsFiles = ['config/jakiri-models.toml']
    disableModels = ['hibernate']
    metaAnnotations = 'all'
}
```

```toml
# jakiri.toml (used by the standalone CLI, or when jakiri {} is empty)
profile = "slop"
ignore_profiles = ["lombok"]
ignore = ["long-file", "wide-directory"]
exclude = [":benchmarks", ":samples"]
exclude_paths = ["**/generated/**"]
disable_models = ["hibernate"]
meta_annotations = "all"   # all (default), project, or off

# Extend built-in Library Models (34 presets in engine/src/main/resources/.../models/)
[models]
files = ["config/jakiri-models/*.toml"]

[models.roots]
entry_annotations = ["com.company.rpc.RpcEndpoint"]
instantiated_annotations = ["com.company.di.ServiceBean"]
binding_annotations = ["com.company.rpc.RpcField"]
entry_supertypes = ["com.company.plugin.Extension"]
member_ref_attributes = ["com.company.resilience.Guarded#fallbackMethod"]
expr_ref_attributes = ["com.company.security.Authorize#value"]

[models.reflection]
payload_param_annotations = ["com.company.rpc.QueryDto"]
instantiated_supertypes = ["com.company.spi.CustomCodec"]
proxy_type_annotations = ["com.company.tx.Transactional"]

[models.async]
blocking_calls = ["com.company.legacy.SyncClient#execute"]
```

Built-in presets cover JDK, Spring/Web/Data/AI/Retry, Resilience4j/Hystrix/MicroProfile Fault Tolerance, Kora, Jakarta/Javax EE, Micronaut, Quarkus, Vaadin, Bukkit/Paper, Dagger/Guice, Hibernate, MyBatis, jOOQ/Spring JDBC/Flyway/Liquibase/BSON, Jackson, Gson/Moshi, MapStruct, Feign, Retrofit, OkHttp/Apache HttpClient, gRPC, GraphQL, Kafka/RabbitMQ/JMS/SQS/Pulsar/Temporal/Axon/Camel/Redis/Quartz, Reactor/RxJava/Mutiny/Netty/Vert.x, Micrometer/OpenTelemetry, SLF4J/Logback/Log4j/Flogger, Guava, Picocli/JCommander, Joda-Time, AWS SDK, JUnit/TestNG/Mockito/JMH/Testcontainers/ArchUnit/Cucumber, Gradle/Android, and AutoService/Error Prone/AutoValue/Immutables. Root and member-binding detection uses a positive allowlist (`entry_annotations`, `instantiated_annotations`, `binding_annotations`, `entry_supertypes`, `member_ref_attributes`, `expr_ref_attributes`), so unknown annotations never silently hide dead code and findings suggest the exact `jakiri.toml` key when a custom annotation is present. Unit-wide flags (`reflective_serializer`, `di_container`) activate only on modules whose resolved Gradle dependencies match the preset's `[library]` coordinates. Composed meta-annotations (e.g. `@AppService` meta-annotated with `@Service`) resolve transitively according to `meta_annotations`.

</details>

**Suppressions** always require a reason; unused ones are flagged as notes and removed by `jakiriFix`:

```java
// jakiri-ignore[unwired-code]: invoked reflectively by plugin host
public class DynamicHook {}

// jakiri-ignore-file[long-file]: cohesive protocol state table
```

`@SuppressWarnings("jakiri:<rule>")` works the same with an adjacent `// <reason>` comment.

**Gradual adoption & CI:** snapshot existing findings with `--write-baseline=jakiri-baseline.json` and pass `--baseline=jakiri-baseline.json` (keyed by symbol, not line number), or emit SARIF 2.1.0 with `--format=sarif --output=build/jakiri.sarif` for GitHub code scanning.

---

Part of the [Pfau Labs `#deslop` linters](https://github.com/orgs/PfauLabs/repositories?q=topic:deslop) alongside [`tsuka`](https://github.com/PfauLabs/tsuka) (TypeScript), [`korsai`](https://github.com/PfauLabs/korsai) (Rust), and [`kotachi`](https://github.com/PfauLabs/kotachi) (Kotlin). Development invariants are in [`AGENTS.md`](AGENTS.md). Licensed under [MIT](LICENSE).

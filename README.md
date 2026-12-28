<p align="center">
  <img src="assets/banner.jpg" alt="jakiri — Compiler-grade anti-slop linter for Java." width="900" />
</p>

<p align="center">
  <a href="https://github.com/PfauLabs/jakiri/releases/latest"><img src="https://img.shields.io/github/v/release/PfauLabs/jakiri?style=flat-square&color=ea580c" alt="Latest release"></a>
  <a href="https://plugins.gradle.org/plugin/io.pfaulabs.jakiri"><img src="https://img.shields.io/gradle-plugin-portal/v/io.pfaulabs.jakiri?style=flat-square&color=334155" alt="Gradle plugin"></a>
  <a href="https://github.com/PfauLabs/jakiri/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/PfauLabs/jakiri/ci.yml?style=flat-square&label=CI" alt="CI"></a>
  <a href="#install"><img src="https://img.shields.io/badge/Java%208%2B-JDK%2021%2B-334155?style=flat-square" alt="Analyzes Java 8+, runs on JDK 21+"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-334155?style=flat-square" alt="MIT license"></a>
</p>

<p align="center">
  <a href="#install">Install</a> ·
  <a href="#measured-on-722k-lines-of-java">Benchmarks</a> ·
  <a href="#coding-agents--ci">Coding agents</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#what-it-catches">What it catches</a> ·
  <a href="#configuration--suppressions">Config</a>
</p>

> **`./gradlew check` passes. `javac -Xlint` is silent. Every test is green — and cross-module bloat still ships.**

`javac`, Error Prone, and Checkstyle inspect one file at a time. Regex and tree-sitter linters cannot resolve inheritance hierarchies, Lombok-generated members, annotation processors, or Spring and Jakarta entry points. LLM reviewers are slow, pricey, and say something different on every run.

**jakiri** reads your Gradle or Maven (3.x and 4.x) build model, compiles every main and test source set in memory with `javac`, merges the full symbol and call graph, and **proves cross-module defects and AI-generated bloat deterministically**:

- **Sees the whole Gradle or Maven build** — traces reachability, field reads, and semantic clones across modules while separating production code from `src/test` and non-production harnesses (`jmh`, `jcstress`, `benchmark`, `gatling`, `fuzz`).
- **Zero LLMs, zero runtime dependencies** — deterministic, offline, byte-identical output on **JDK 21+**, analyzing **Java 8+** builds up to the host JDK.
- **Understands real Java builds** — respects JPMS `module-info.java`, Multi-Release JARs, Lombok, annotation processors, published APIs, and 43 built-in framework model packs.
- **Verified `jakiri fix`** — mechanically removes dead code, write-only fields, redundant `@Nullable` annotations, overwide `public` modifiers, and unused suppressions, and corrects 20 kinds of bugs that have one clear fix, verifying every batch in memory with `javac`.

<p align="center">
  <img src="assets/demo.gif" width="900" alt="./gradlew test passes cleanly, then jakiri check --profile slop catches write-only-state, semantic-clone, and unwired-code on ClawRunr/JavaClaw, and jakiri fix applies mechanical fixes verified in memory with javac">
</p>

## Install

### Gradle plugin (recommended)

Add the settings plugin to `settings.gradle.kts` (wires into `./gradlew check` and supports Configuration Cache and Isolated Projects):

```kotlin
plugins {
    id("io.pfaulabs.jakiri") version "0.11.0"
}
```

```bash
./gradlew jakiriCheck                      # lint the entire build (all 120 rules)
./gradlew jakiriCheck --rule-profile=slop  # only the 9 highest-precision rules
./gradlew jakiriFix --preview              # preview mechanical fixes
./gradlew jakiriFix                        # apply fixes, verified in memory with javac
```

### Maven plugins (Maven 3 &amp; Maven 4)

Run on any Maven reactor without editing `pom.xml` (no prior `mvn install` required; run `generate-test-sources` first if your build uses code generators like Protobuf):

```bash
# Maven 3.9+
mvn io.pfaulabs:jakiri-maven-plugin:0.11.0:check

# Maven 4.0+ (native Maven 4 API: <sources> multi-release targetVersion, processor dependency types)
mvn io.pfaulabs:jakiri-maven4-plugin:0.11.0:check
```

Or wire into `mvn verify` in your root `pom.xml` (`jakiri-maven-plugin` for Maven 3, `jakiri-maven4-plugin` for Maven 4):

```xml
<plugin>
  <groupId>io.pfaulabs</groupId>
  <artifactId>jakiri-maven-plugin</artifactId> <!-- or jakiri-maven4-plugin for Maven 4 -->
  <version>0.11.0</version>
  <executions>
    <execution>
      <goals><goal>check</goal></goals>
    </execution>
  </executions>
</plugin>
```

Available goals: `jakiri:check` (`-Djakiri.profile=slop`, `-Djakiri.format=json|sarif`, `-Djakiri.output=target/jakiri.sarif`, `-Djakiri.exclude=:benchmarks`, `-Djakiri.failOnFindings=false`), `jakiri:fix` (`-Djakiri.preview=true`, `-Djakiri.allowDirty=true`), and `jakiri:baseline` (`-Djakiri.writeBaseline=jakiri-baseline.json`).

### Standalone CLI (Gradle builds)

Runs offline on **JDK 21+** across **macOS**, **Linux**, and **Windows** for Gradle builds. Maven projects are analyzed directly by the Maven plugins above so jakiri reads resolved source roots, artifacts, and compiler settings natively inside the Maven reactor without parsing `pom.xml` externally.

```bash
# macOS / Linux (Homebrew)
brew install PfauLabs/tap/jakiri

# macOS / Linux (shell)
curl -LsSf https://github.com/PfauLabs/jakiri/releases/latest/download/install.sh | sh
```

```powershell
# Windows (PowerShell)
irm https://github.com/PfauLabs/jakiri/releases/latest/download/install.ps1 | iex
```

Run from any Gradle build root:

```bash
jakiri check --profile slop   # high-precision structural bugs & AI slop
jakiri check                  # all 120 rules
jakiri fix --dry-run          # preview mechanical fixes verified with javac
```

A big project gets hundreds of findings, and most of them are about unused or repeated code. So the output ends with the few that matter most, such as holes in the security and lost data:

```text
look at these first:
  missing-owner-check: anyone can read every `Note` here by its number, since nothing looks at the owner
    --> src/main/java/com/example/Notes.java:21:16
  stuck-process: this timeout never fires, since the output is read to its end before it starts
    --> src/main/java/com/example/Converter.java:19:14

864 findings in 301 files, 41 bugs
```

In the JSON each finding has an `impact`: `high` if data gets lost or into the wrong hands, a feature always fails or the program hangs, `medium` for other bugs, and `low` for the rest.

On a project that already has findings, `--since` reports only the new ones:

```bash
jakiri check --since origin/main   # what this branch adds
jakiri check --since HEAD          # what the uncommitted changes add
```

jakiri checks the whole project a second time as it was, in a temporary directory, and hides the findings of that run. So it also sees that a change in one file leaves code in another one unused. The second run takes what did not change from the cache.

<details>
<summary><b>What <code>--since</code> compares</b></summary>

- The older state is the commit where `HEAD` left the history of the revision, so later commits on `origin/main` do not matter.
- Both runs use the `jakiri.toml` of today. Turning a rule on brings no old findings.
- A finding is known by the rule and the names of the code, as in a baseline. Renaming the code makes it new.
- Gradle runs in the temporary directory too, and generates sources there again. It has to work for the older state, and the code has to compile. A build that `includeBuild` takes from outside of the repository is not found there.
- Files that git ignores, such as `local.properties`, are taken as they are today, except for hidden directories, `build`, `target` and `node_modules`. The jars of modules that `--exclude` names are those of today.
- Files in Git LFS stay pointers in the older state. A build that needs one, such as a jar, does not work there.
- A shallow clone lacks the older state. In GitHub Actions, `actions/checkout` needs `fetch-depth: 0` for `origin/main`, or `fetch-depth: 2` for `HEAD^` in a pull request.
- Only the command line has this option. With the Gradle and Maven plugins, use a baseline.

</details>

<details>
<summary><b>Manual Windows ZIP, CLI flags &amp; exit codes</b></summary>

**Manual Windows ZIP:** download `jakiri-<version>.zip` from [GitHub Releases](https://github.com/PfauLabs/jakiri/releases), unpack it, and put `bin\` on `PATH`.

**Useful flags:**

```bash
jakiri check path/to/project --only write-only-state,unwired-code
jakiri check . --ignore long-file,wide-directory
jakiri check . --ignore-profile lombok,experimental
jakiri check . --exclude :benchmarks,:samples
jakiri check . --format json
jakiri check . --format sarif > jakiri.sarif
jakiri check . --since origin/main
jakiri check . --write-baseline jakiri-baseline.json
jakiri check . --baseline jakiri-baseline.json
jakiri fix . --allow-dirty
```

Also supports `--color` (`auto`, `always`, `never`), `--timings` (per-phase timing breakdown on `stderr`), and `JAKIRI_JAVA_HOME` / `JAVA_HOME` (stripping `JAKIRI_*` before spawning Gradle). Exit codes: `0` clean (or info-only), `1` warning/error findings, `2` compiler or config error. Pin installer versions with `JAKIRI_VERSION=<version>`.

</details>

## Measured on 722K lines of Java

Evaluated across **11 pinned Java + Gradle repositories** (**722K LOC** of production Java, **353 hand-labeled findings** in [`scripts/corpus/`](scripts/corpus/)). Reference libraries and `kestra` average **1.42–1.43 findings/KLOC**, while unchecked agent-written repos reach **9.15–22.22 findings/KLOC** — and CI-gated `apache/solr-mcp` scores **0.00**. Wall time: `disruptor` in **2.6s**, `NullAway` in **3.9s**, `JUnit 6` (97K LOC) in **11.7s**, `kestra` (179K LOC) in **70.9s**.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/leaderboard-dark.png">
    <img src="assets/leaderboard-light.png" width="880" alt="Findings per 1,000 lines of Java across 11 real repositories (722K LOC)">
  </picture>
</p>

<details>
<summary><b>Full 11-repository corpus &amp; precision tables (353 hand-labeled findings)</b></summary>

| Repository | Kind | Prod KLOC | Findings (`all`) | /KLOC | Wall time |
|---|---|---:|---:|---:|---:|
| [`junit-team/junit-framework`](https://github.com/junit-team/junit-framework) (JUnit 6) | reference library | 96.70 | 71 | 0.73 | 11.7s |
| [`uber/NullAway`](https://github.com/uber/NullAway) | reference library | 38.50 | 39 | 1.01 | 3.9s |
| [`kora-projects/kora`](https://github.com/kora-projects/kora) | reference library | 115.54 | 209 | 1.81 | 13.7s |
| [`RoaringBitmap/RoaringBitmap`](https://github.com/RoaringBitmap/RoaringBitmap) | reference library | 55.48 | 102 | 1.84 | 3.7s |
| [`LMAX-Exchange/disruptor`](https://github.com/LMAX-Exchange/disruptor) | reference library | 15.58 | 38 | 2.44 | 2.6s |
| [`kestra-io/kestra`](https://github.com/kestra-io/kestra) | reference app | 178.61 | 254 | 1.42 | 70.9s |
| [`apache/solr-mcp`](https://github.com/apache/solr-mcp) | agent-written | 7.31 | 0 | 0.00 | 5.0s |
| [`PIsberg/async-test-lib`](https://github.com/PIsberg/async-test-lib) | agent-written | 188.34 | 270 | 1.43 | 59.8s |
| [`ClawRunr/JavaClaw`](https://github.com/ClawRunr/JavaClaw) | agent-written | 11.58 | 106 | 9.15 | 7.6s |
| [`silentchainai/SILENTCHAIN`](https://github.com/silentchainai/SILENTCHAIN) | agent-written | 6.74 | 93 | 13.80 | 3.1s |
| [`themoah/klag`](https://github.com/themoah/klag) | agent-written | 7.56 | 168 | 22.22 | 21.3s |

Hand-labeled precision ([`precision.md`](scripts/corpus/results/precision.md), 95% Wilson CI):

| Rule | Profile | TP | FP | Precision | 95% CI | Repos |
|---|---|---:|---:|---:|---|---:|
| `write-only-state` | `slop` | 39 | 0 | **1.00** | `[0.91, 1.00]` | 5 |
| `unwired-code` | `slop` | 66 | 2 | **0.97** | `[0.90, 0.99]` | 10 |
| `time-in-test` | `slop` | 44 | 2 | **0.96** | `[0.85, 0.99]` | 5 |
| `semantic-clone` | `slop` | 96 | 2 | **0.98** | `[0.93, 0.99]` | 14 |
| `overwide-visibility` | `architecture` | 39 | 1 | **0.97** | `[0.87, 1.00]` | 6 |
| `repeated-logic` | `experimental` | 22 | 2 | **0.92** | `[0.74, 0.98]` | 13 |
| `pass-through` | `experimental` | 26 | 0 | **1.00** | `[0.87, 1.00]` | 8 |
| `exception-cause-erasure` | `experimental` | 20 | 0 | **1.00** | `[0.84, 1.00]` | 3 |
| `overwide-contract` | `experimental` | 6 | 0 | **1.00** | `[0.61, 1.00]` | 2 |
| `unused-contract-member` | `experimental` | 6 | 0 | **1.00** | `[0.61, 1.00]` | 3 |
| `inert-config-field` | `experimental` | 3 | 0 | **1.00** | `[0.44, 1.00]` | 1 |
| `fake-implementation` | `experimental` | 2 | 0 | **1.00** | `[0.34, 1.00]` | 1 |
| `single-impl-abstraction` | `experimental` | 7 | 1 | **0.88** | `[0.53, 0.98]` | 5 |
| `silent-exception` | `experimental` | 34 | 11 | **0.76** | `[0.61, 0.86]` | 3 |

The nine newest rules were labeled on 28 repositories, among them nine more agent-written applications. That is also where they were tuned, so those figures flatter them. As a check, a frozen build ran on 40 repositories it had never seen ([`heldout/`](scripts/corpus/heldout/): pinned commits, every label with its reason). Separate agents labeled every finding of the rare rules and a random sample of 60 for `test-only-code` and `unread-property`, trying to refute each one. A second agent relabeled a random third without seeing the first labels and agreed on all 54.

| Rule | Unseen: TP | FP | Precision | 95% CI | After fixes¹ | Tuned corpus |
|---|---:|---:|---:|---|---:|---:|
| `constant-parameter` | 16 | 1 | **0.94** | `[0.73, 0.99]` | 16/16 | 37/37 |
| `unproduced-variant` | 10 | 1 | **0.91** | `[0.62, 0.98]` | 10/10 | 16/16 |
| `test-only-code` | 50 | 10 | **0.83** | `[0.72, 0.91]` | 50/56 | 48/53 |
| `unread-property` | 50 | 10 | **0.83** | `[0.72, 0.91]` | 50/52 | 41/45 |
| `test-without-subject` | 6 | 1 | **0.86** | `[0.49, 0.97]` | 6/7 | 2/3 |
| `never-assigned-field` | 4 | 0 | **1.00** | `[0.51, 1.00]` | 4/4 | 1/1 |
| `skipped-test` | 1 | 3 | **0.25** | `[0.05, 0.70]` | 1/1 | 2/2 |
| `ineffective-annotation` | 0 | 0 | — | — | — | 8/8 |
| `lossy-copy` | 0 | 0 | — | — | — | 6/8 |

¹ The same labels after the causes of the false positives were fixed. These repositories are no longer unseen, so the figure is optimistic.

The bug rules are the youngest. On the tuned corpus 33 of their 36 clear findings hold up. A frozen build then ran on 35 of the held-out repositories, none of which it had seen, and reported 158 findings, of which 16 are real bugs. 126 of the false ones come from a single repository, where Spring closes the JDBC statements that `unclosed-resource` took for leaks. With the causes fixed, all 16 are still reported and one false finding is left. Written after that run, `incomplete-mapping` has not had such a test. Five of the 15 rules have not found anything yet outside of their samples: `modified-while-iterating`, `exact-class-key`, `lock-order`, `stale-flag` and `wrong-argument-checked`. So all of them stay `experimental`.

The 26 rules after them look at applications. A frozen build with all 41 bug rules ran on 16 repositories that played no part in writing the 26, most of them web applications, and reported 131 findings, of which 90 hold up. `query-in-loop` got 50 of 58 right and `missing-timeout` 16 of 17, and all the others together 24 of 56. With the causes fixed, 88 of the 90 are still reported, next to 6 false ones. Every second one of the 26 has not found a real bug outside of its sample yet: `sql-injection`, `command-injection`, `logged-secret`, `unguarded-endpoint`, `growing-collection`, `read-only-write`, `incomplete-cache-key`, `lost-thread-context`, `unsubscribed-publisher`, `identity-lookup`, `endless-recursion`, `unrounded-division` and `crossed-mapping`. The labels leave out the findings of the security rules that hold up.

The 11 newest rules look for mistakes that nobody notices: settings that nothing reads, rights that nothing checks, changes that nothing commits. On 12 repositories that they had not seen, 6 of their 11 findings held up. With the causes fixed, a second frozen build ran on 8 others and reported 5, of which 4 were right, along with 4 endpoints whose `@PreAuthorize` nothing checks. `unknown-config-key` found 10 dead settings in two applications of the tuned corpus, one of them a limit that a wrong name had turned off. On 5 more repositories, 6 of 12 findings held up. Five of the wrong ones were settings that Spring Boot reads itself, which the rule now knows. `lazy-outside-transaction` and `blocked-event-loop` have found nothing outside of their samples yet.

The 17 rules after them are about transactions, state that requests share, dates and a few more holes in the security. In 8 applications that also helped to write them they found 38 places: 25 queries of one shop that load a whole table to show one page, imports that lose all of their work after one bad entry, a ticket scanner that shows 15:30 as 03:30. On the 5 repositories that they had not seen they reported nothing. Only the lazy relations that `query-in-loop` now looks at showed up there, 4 times, all of them right. 12 of the 17 have found nothing outside of their samples yet.

The 12 newest rules came about the other way round: each one started with a real bug in one of 13 applications. There they report 38 places, and all of them hold up. 12 are external programs that can hang. That says little, since the rules were written for these. On 11 repositories that played no part in it, they reported 8 findings, of which 5 hold up. One of the 3 wrong ones is fixed.

Rules that find nothing could also be blind. To tell, a script broke 20 of the applications on purpose, for example by deleting each `@Modifying`, and looked whether the rule for it noticed. It did for 42 of 43 of these queries, 30 of 31 wrong patterns for dates and 12 of 14 divisions without rounding. Two rules turned out to be blind in many projects and are fixed: `xml-external-entities` took any class with `Entity` in its name for a protection, and `leftover-thread-local` a map with the data of a request for a cache.

Reproduce with `python3 scripts/corpus/run.py` ([`scripts/corpus/manifest.tsv`](scripts/corpus/manifest.tsv)).

</details>

## Coding agents &amp; CI

Every finding (`--format json`) is structured as a repair contract — `evidence`, `fix`, `legit_if`, a ready-to-paste `suppress` comment, and a symbol-keyed `fingerprint` (or `--format sarif` for GitHub Code Scanning).

Install the [**deslop-linters** agent plugin](https://github.com/PfauLabs/linters-agent-plugins) once for Claude Code, Codex, and Antigravity so coding agents run `jakiri fix` first and repair structural issues instead of muting warnings:

```bash
# Claude Code
claude plugin install deslop-linters --marketplace PfauLabs/linters-agent-plugins
# Codex
codex plugin marketplace add PfauLabs/linters-agent-plugins && codex plugin add deslop-linters@deslop-linters
# Antigravity
agy plugin install https://github.com/PfauLabs/linters-agent-plugins
```

Without the plugin, add one line to `AGENTS.md` / `CLAUDE.md`:

> After Java changes, run `./gradlew jakiriCheck` and fix what it reports (or add `// jakiri-ignore[<rule>]: <reason>` only when `legit if` holds).

<details>
<summary><b>GitHub Action</b></summary>

```yaml
- uses: actions/checkout@v7
- uses: actions/setup-java@v6
  with:
    distribution: temurin
    java-version: 21
- uses: PfauLabs/jakiri@vX.Y.Z
  # with:
  #   path: backend                          # the project, `.` by default
  #   profile: slop                          # all rules by default
  #   only: write-only-state,semantic-clone  # run just these rules
  #   ignore: time-in-test                   # skip these rules
  #   baseline: jakiri-baseline.json         # accept the findings in this file
  #   since: HEAD^                           # only what a pull request adds
  #   sarif: jakiri.sarif                    # a report for github/codeql-action/upload-sarif
  #   fail-on-findings: false                # report without failing the step
```

Set up the rules in the `jakiri { }` block, the POM or `jakiri.toml`, so that local runs and CI agree, and leave `with:` for what only CI needs, such as `sarif`.

Findings become annotations on the pull request and fail the step. The action needs JDK 21+ and runs jakiri the way your build does:

| Build | What runs |
|---|---|
| Gradle with the jakiri plugin | `jakiriCheck`, with the version and the `jakiri { }` block of `settings.gradle(.kts)` |
| Maven | `jakiri:check` of the Maven 3 or 4 plugin, with the version and configuration of the POM if it declares the plugin |
| Gradle without the plugin | the standalone CLI |

`jakiri.toml` applies where the build sets nothing. `with:` overrides both, except for what the POM configures. Without a version in the build, the tag of the action decides.

`since` works where the standalone CLI runs. In a pull request, use `since: HEAD^` with `fetch-depth: 2` in `actions/checkout`. For the other builds, use `baseline`.

</details>

## How it works

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/arch-dark.png">
    <img src="assets/arch-light.png" width="880" alt="Two-phase jakiri architecture: :semantic in-memory javac extraction into pointer-free ProgramFacts and :engine whole-program analysis">
  </picture>
</p>

- **Zero disruption to analyzed builds.** Compiles every unit in memory via `javac`'s Compiler Tree API with per-unit incremental caching under `$TMPDIR`; project build files and lockfiles stay untouched.
- **Published libraries stay safe.** Modules publishing artifacts (`maven-publish`, `ivy-publish`, `java-gradle-plugin`, `vanniktech`, `plugin-publish`, Maven deployment), and the modules they expose to their users, preserve their exported API — including `public`/`protected` members re-exported through published subclasses and sub-interfaces (respecting JPMS `exports`) — while internal packages and closed-world apps (including executable Spring Boot `bootJar`/`bootWar` apps without `java-library`) are checked in full.
- **Honest on real Java stacks.** Understands Spring, Micronaut, Quarkus, Jakarta EE, JPA, Jackson/REST DTOs, Picocli, JUnit (`@MethodSource`, `@FieldSource`, `@EnabledIf`), `META-INF/services`, `VarHandle`/`Atomic*FieldUpdater` reflective field access, `record` component interface overrides, cross-language Kotlin/Groovy/Scala refs, and skips generated code and benchmark/stress harnesses (`jmh`, `jcstress`, `benchmark`, `gatling`, `fuzz`). Fails fast with exit code `2` on compiler errors — never partial results.

## What it catches

All **120 rules** run by default (`lombok` rules activate automatically only on modules with Lombok on the annotation processor path; `info`-severity rules report without failing the build). Rules graduate to **`slop`** only after proving **≥ 80% precision** across **≥ 30** hand-labeled findings from **≥ 3** real repositories:

- **Dead code &amp; state** — [`unwired-code`](docs/rules/unwired-code.md) *(autofix, 97%)* (declarations and clusters unreachable from any entry point or public API), [`write-only-state`](docs/rules/write-only-state.md) *(autofix, 100%)* (fields or collections written and never read), [`test-only-code`](docs/rules/test-only-code.md) (tested and never wired in), [`unproduced-variant`](docs/rules/unproduced-variant.md) (checked for and never produced), [`unread-property`](docs/rules/unread-property.md), [`never-assigned-field`](docs/rules/never-assigned-field.md), [`lossy-copy`](docs/rules/lossy-copy.md) (a copy that forgets a property), [`inert-config-field`](docs/rules/inert-config-field.md), [`fake-implementation`](docs/rules/fake-implementation.md).
- **Duplication &amp; boilerplate** — [`semantic-clone`](docs/rules/semantic-clone.md) *(98%)* (methods with identical normalized AST and symbol resolution after renaming locals), [`repeated-logic`](docs/rules/repeated-logic.md) (methods that were copied and then changed, code that writes out an existing method, shared blocks), [`class-could-be-record`](docs/rules/class-could-be-record.md) (immutable Java 16+ data carriers with 0 subclasses), plus 7 auto-activated Lombok rules ([`lombok-utility-class`](docs/rules/lombok-utility-class.md), [`lombok-logger`](docs/rules/lombok-logger.md), [`lombok-data-class`](docs/rules/lombok-data-class.md), [`lombok-constructor`](docs/rules/lombok-constructor.md), [`lombok-accessor`](docs/rules/lombok-accessor.md), [`lombok-standard-methods`](docs/rules/lombok-standard-methods.md), [`lombok-builder`](docs/rules/lombok-builder.md)).
- **Hollow layers &amp; overwide contracts** — [`pass-through`](docs/rules/pass-through.md), [`pass-through-layer`](docs/rules/pass-through-layer.md), [`single-impl-abstraction`](docs/rules/single-impl-abstraction.md), [`injected-methods`](docs/rules/injected-methods.md), [`overwide-contract`](docs/rules/overwide-contract.md) *(autofix)*, [`constant-parameter`](docs/rules/constant-parameter.md) (a flag nobody turns on), [`unused-contract-member`](docs/rules/unused-contract-member.md), [`ineffective-annotation`](docs/rules/ineffective-annotation.md) (`@Transactional`, `@Async` or `@Scheduled` that never takes effect).
- **Bugs in applications** (new, `experimental` except for the first two) — [`query-in-loop`](docs/rules/query-in-loop.md) *(87%)* (one query for each element of a loop, also through getters), [`missing-timeout`](docs/rules/missing-timeout.md) *(98%)* (a request that may wait forever), [`call-in-transaction`](docs/rules/call-in-transaction.md) (a transaction that waits for another server), [`commit-on-exception`](docs/rules/commit-on-exception.md) (half of the work stays after a checked exception), [`read-only-write`](docs/rules/read-only-write.md) (a change in a read-only transaction), [`shared-unsafe-object`](docs/rules/shared-unsafe-object.md) (a `SimpleDateFormat` or `HashMap` that requests share), [`lost-thread-context`](docs/rules/lost-thread-context.md) (the logged-in user, asked for in another thread), [`unsubscribed-publisher`](docs/rules/unsubscribed-publisher.md) (a `Mono` that never runs), [`growing-collection`](docs/rules/growing-collection.md) (a map that requests fill and nothing empties), [`load-all`](docs/rules/load-all.md) (a whole table to keep a few rows), [`incomplete-cache-key`](docs/rules/incomplete-cache-key.md) (a cached result that goes to the wrong caller), [`unknown-config-key`](docs/rules/unknown-config-key.md) (a typo in `application.yml`), [`write-after-commit`](docs/rules/write-after-commit.md) (a change that nothing commits), [`lazy-outside-transaction`](docs/rules/lazy-outside-transaction.md) (`LazyInitializationException` in a scheduled task), [`cascade-to-shared`](docs/rules/cascade-to-shared.md) (a post that deletes the tags of all others), [`call-under-lock`](docs/rules/call-under-lock.md) (all requests wait for one), [`blocked-event-loop`](docs/rules/blocked-event-loop.md) (a JDBC query on a thread of WebFlux), [`lock-before-commit`](docs/rules/lock-before-commit.md) (a lock that ends before the transaction), [`rollback-despite-catch`](docs/rules/rollback-despite-catch.md) (`UnexpectedRollbackException`), [`missing-modifying`](docs/rules/missing-modifying.md) (an update that fails on its first call), [`update-without-transaction`](docs/rules/update-without-transaction.md) (another one), [`in-memory-paging`](docs/rules/in-memory-paging.md) (a page that loads the whole table), [`modified-cache`](docs/rules/modified-cache.md) (a change that everyone gets), [`stale-cache`](docs/rules/stale-cache.md) (old data until the next restart), [`blocked-scheduler`](docs/rules/blocked-scheduler.md) (one slow job stops all others), [`endless-relation`](docs/rules/endless-relation.md) (JSON that never ends), [`leftover-thread-local`](docs/rules/leftover-thread-local.md) (the user of the request before), [`shared-request-state`](docs/rules/shared-request-state.md) (a field of a controller that all requests write), [`racy-insert`](docs/rules/racy-insert.md) (two requests that insert the same row), [`replace-without-transaction`](docs/rules/replace-without-transaction.md) (old rows deleted, new ones not there yet), [`missed-eviction`](docs/rules/missed-eviction.md) (a `@CacheEvict` that removes nothing), [`unheard-event`](docs/rules/unheard-event.md) (an event without a listener), [`unknown-variable`](docs/rules/unknown-variable.md) (`#userId` or a `@PathVariable` that does not exist), [`missing-template`](docs/rules/missing-template.md) and [`missing-message`](docs/rules/missing-message.md) (a page or a text that no file has).
- **Security** (new, all `experimental`) — [`sql-injection`](docs/rules/sql-injection.md), [`path-traversal`](docs/rules/path-traversal.md), [`command-injection`](docs/rules/command-injection.md), [`request-forgery`](docs/rules/request-forgery.md), [`secret-in-response`](docs/rules/secret-in-response.md) (a password in the JSON), [`logged-secret`](docs/rules/logged-secret.md), [`guessable-secret`](docs/rules/guessable-secret.md) (a token made with `Random`), [`unguarded-endpoint`](docs/rules/unguarded-endpoint.md) (the one handler without `@PreAuthorize`), [`unchecked-constraints`](docs/rules/unchecked-constraints.md) (`@NotNull` without `@Valid`), [`shadowed-security-rule`](docs/rules/shadowed-security-rule.md) (an admin path behind `/api/**`), [`open-redirect`](docs/rules/open-redirect.md), [`hardcoded-secret`](docs/rules/hardcoded-secret.md), [`weak-password-hash`](docs/rules/weak-password-hash.md) (MD5 or SHA-256), [`disabled-certificate-check`](docs/rules/disabled-certificate-check.md), [`open-cors`](docs/rules/open-cors.md) (any site may use the login of your users), [`unverified-token`](docs/rules/unverified-token.md) (a JWT that anyone can write), [`xml-external-entities`](docs/rules/xml-external-entities.md), [`unsafe-deserialization`](docs/rules/unsafe-deserialization.md), [`missing-owner-check`](docs/rules/missing-owner-check.md) (a record of somebody else, by its number), [`early-exit-comparison`](docs/rules/early-exit-comparison.md) (an API key compared with `equals`), [`endless-token`](docs/rules/endless-token.md) (a JWT that never expires), [`untrusted-format`](docs/rules/untrusted-format.md) (a `%` in the text of a user makes `String.format` throw). The first four follow text from a request through the methods of the project to the call that acts on it.
- **Bugs** (new, all `experimental`) — [`unprotected-schedule`](docs/rules/unprotected-schedule.md) (a periodic task that one exception stops for good), [`unclosed-resource`](docs/rules/unclosed-resource.md) (files, connections and thread pools that stay open), [`incomplete-mapping`](docs/rules/incomplete-mapping.md) (a `toDto()` that forgets a property), [`impossible-condition`](docs/rules/impossible-condition.md) (a branch that never runs), [`unused-result`](docs/rules/unused-result.md) (a call that only computes a value nobody uses), [`immutable-modified`](docs/rules/immutable-modified.md) (a change of a `List.of` from another method), [`modified-while-iterating`](docs/rules/modified-while-iterating.md) (a loop whose callee changes the list), [`inconsistent-lock`](docs/rules/inconsistent-lock.md) (a field changed without its lock), [`lock-order`](docs/rules/lock-order.md) (two locks taken in both orders), [`lost-update`](docs/rules/lost-update.md) (get, change and put on a `ConcurrentHashMap`), [`stale-flag`](docs/rules/stale-flag.md) (a loop that waits for a field without `volatile`), [`wrong-delegate`](docs/rules/wrong-delegate.md), [`exact-class-key`](docs/rules/exact-class-key.md), [`log-placeholders`](docs/rules/log-placeholders.md), [`wrong-argument-checked`](docs/rules/wrong-argument-checked.md), [`unrounded-division`](docs/rules/unrounded-division.md) (`BigDecimal.divide` that throws for 1 / 3), [`never-equal-comparator`](docs/rules/never-equal-comparator.md), [`identity-lookup`](docs/rules/identity-lookup.md), [`endless-recursion`](docs/rules/endless-recursion.md), [`uninjected-instance`](docs/rules/uninjected-instance.md), [`crossed-mapping`](docs/rules/crossed-mapping.md) (`setCity(getStreet())`), [`wrong-date-pattern`](docs/rules/wrong-date-pattern.md) (`hh` for `HH`, `mm` for `MM`), [`leftover-temp-file`](docs/rules/leftover-temp-file.md), [`stuck-process`](docs/rules/stuck-process.md) (an external program that can hang forever), [`unchecked-status`](docs/rules/unchecked-status.md) (an error page taken for data). They follow values, exceptions, locks and open files from method to method. What Error Prone and NullAway already find is left to them.
- **Errors, async &amp; tests** — [`time-in-test`](docs/rules/time-in-test.md) *(96%)* (`Thread.sleep` outside polling loops and wall-clock `now()` assertions), [`test-without-subject`](docs/rules/test-without-subject.md) (tests that never reach production code), [`skipped-test`](docs/rules/skipped-test.md) (tests JUnit or Maven passes over), [`blocking-in-async`](docs/rules/blocking-in-async.md), [`exception-cause-erasure`](docs/rules/exception-cause-erasure.md), [`silent-exception`](docs/rules/silent-exception.md), [`stringly-matched-exception`](docs/rules/stringly-matched-exception.md).
- **Architecture** — [`overwide-visibility`](docs/rules/overwide-visibility.md) *(autofix, 97%)*, [`package-cycle`](docs/rules/package-cycle.md), [`long-file`](docs/rules/long-file.md), [`wide-directory`](docs/rules/wide-directory.md).

<details>
<summary><b>Full rule catalog (9 <code>slop</code> + 4 <code>architecture</code> + 7 <code>lombok</code> + 99 <code>experimental</code> rules)</b></summary>

| Rule (`slop`) | Precision | Autofix | Catches |
|---|---:|:---:|---|
| [`write-only-state`](docs/rules/write-only-state.md) | 100% | Yes | Fields or collections written in production and never read |
| [`unwired-code`](docs/rules/unwired-code.md) | 97% | Yes | Declarations and clusters unreachable from any entry point or public API |
| [`time-in-test`](docs/rules/time-in-test.md) | 96% | — | `Thread.sleep` (outside polling loops) and assertions against wall-clock `now()` |
| [`semantic-clone`](docs/rules/semantic-clone.md) | 98% | — | Methods with identical normalized AST and symbol resolution after renaming locals |
| [`missing-timeout`](docs/rules/missing-timeout.md) | 98%¹ | — | Requests to other servers that may wait forever |
| [`constant-parameter`](docs/rules/constant-parameter.md) | 94%¹ | — | Parameters a method branches on that have the same constant value at every call |
| [`query-in-loop`](docs/rules/query-in-loop.md) | 87%¹ | — | Loops that send a query or a request for each element, also through other methods |
| [`unread-property`](docs/rules/unread-property.md) | 83%¹ | — | Record components and Lombok fields that production code fills in and never reads |
| [`class-could-be-record`](docs/rules/class-could-be-record.md) | — | — | Immutable data-carrier classes (Java 16+) with 0 subclasses across the build |

¹ On repositories the rule was not tuned on; see the tables above.

| Profile / Group | Rules |
|---|---|
| **Architecture** (`architecture`) | [`overwide-visibility`](docs/rules/overwide-visibility.md) *(autofix, 97%)* · [`package-cycle`](docs/rules/package-cycle.md) · [`long-file`](docs/rules/long-file.md) · [`wide-directory`](docs/rules/wide-directory.md) |
| **Lombok** (`lombok`) | [`lombok-utility-class`](docs/rules/lombok-utility-class.md) · [`lombok-logger`](docs/rules/lombok-logger.md) · [`lombok-data-class`](docs/rules/lombok-data-class.md) · [`lombok-constructor`](docs/rules/lombok-constructor.md) · [`lombok-accessor`](docs/rules/lombok-accessor.md) *(info)* · [`lombok-standard-methods`](docs/rules/lombok-standard-methods.md) *(info)* · [`lombok-builder`](docs/rules/lombok-builder.md) *(info)* |
| **Bugs** (`experimental`) | [`unprotected-schedule`](docs/rules/unprotected-schedule.md) · [`unclosed-resource`](docs/rules/unclosed-resource.md) *(autofix)* · [`incomplete-mapping`](docs/rules/incomplete-mapping.md) · [`impossible-condition`](docs/rules/impossible-condition.md) · [`unused-result`](docs/rules/unused-result.md) *(autofix)* · [`immutable-modified`](docs/rules/immutable-modified.md) *(autofix)* · [`modified-while-iterating`](docs/rules/modified-while-iterating.md) *(autofix)* · [`inconsistent-lock`](docs/rules/inconsistent-lock.md) · [`lock-order`](docs/rules/lock-order.md) · [`lost-update`](docs/rules/lost-update.md) *(autofix)* · [`stale-flag`](docs/rules/stale-flag.md) *(autofix)* · [`wrong-delegate`](docs/rules/wrong-delegate.md) *(autofix)* · [`exact-class-key`](docs/rules/exact-class-key.md) · [`log-placeholders`](docs/rules/log-placeholders.md) *(autofix)* · [`wrong-argument-checked`](docs/rules/wrong-argument-checked.md) *(autofix)* · [`unrounded-division`](docs/rules/unrounded-division.md) *(autofix)* · [`never-equal-comparator`](docs/rules/never-equal-comparator.md) · [`identity-lookup`](docs/rules/identity-lookup.md) · [`endless-recursion`](docs/rules/endless-recursion.md) · [`uninjected-instance`](docs/rules/uninjected-instance.md) · [`crossed-mapping`](docs/rules/crossed-mapping.md) *(autofix)* · [`wrong-date-pattern`](docs/rules/wrong-date-pattern.md) *(autofix)* · [`leftover-temp-file`](docs/rules/leftover-temp-file.md) · [`stuck-process`](docs/rules/stuck-process.md) · [`unchecked-status`](docs/rules/unchecked-status.md) |
| **Bugs in applications** (`experimental`) | [`call-in-transaction`](docs/rules/call-in-transaction.md) · [`commit-on-exception`](docs/rules/commit-on-exception.md) *(autofix)* · [`read-only-write`](docs/rules/read-only-write.md) · [`shared-unsafe-object`](docs/rules/shared-unsafe-object.md) · [`lost-thread-context`](docs/rules/lost-thread-context.md) · [`unsubscribed-publisher`](docs/rules/unsubscribed-publisher.md) · [`growing-collection`](docs/rules/growing-collection.md) · [`load-all`](docs/rules/load-all.md) *(autofix)* · [`incomplete-cache-key`](docs/rules/incomplete-cache-key.md) · [`unknown-config-key`](docs/rules/unknown-config-key.md) · [`write-after-commit`](docs/rules/write-after-commit.md) · [`lazy-outside-transaction`](docs/rules/lazy-outside-transaction.md) · [`cascade-to-shared`](docs/rules/cascade-to-shared.md) *(autofix)* · [`call-under-lock`](docs/rules/call-under-lock.md) · [`blocked-event-loop`](docs/rules/blocked-event-loop.md) · [`lock-before-commit`](docs/rules/lock-before-commit.md) · [`rollback-despite-catch`](docs/rules/rollback-despite-catch.md) · [`missing-modifying`](docs/rules/missing-modifying.md) *(autofix)* · [`update-without-transaction`](docs/rules/update-without-transaction.md) · [`in-memory-paging`](docs/rules/in-memory-paging.md) · [`modified-cache`](docs/rules/modified-cache.md) · [`stale-cache`](docs/rules/stale-cache.md) · [`blocked-scheduler`](docs/rules/blocked-scheduler.md) · [`endless-relation`](docs/rules/endless-relation.md) · [`leftover-thread-local`](docs/rules/leftover-thread-local.md) · [`shared-request-state`](docs/rules/shared-request-state.md) · [`racy-insert`](docs/rules/racy-insert.md) · [`replace-without-transaction`](docs/rules/replace-without-transaction.md) *(autofix)* · [`missed-eviction`](docs/rules/missed-eviction.md) · [`unheard-event`](docs/rules/unheard-event.md) · [`unknown-variable`](docs/rules/unknown-variable.md) · [`missing-template`](docs/rules/missing-template.md) · [`missing-message`](docs/rules/missing-message.md) |
| **Security** (`experimental`) | [`sql-injection`](docs/rules/sql-injection.md) · [`path-traversal`](docs/rules/path-traversal.md) · [`command-injection`](docs/rules/command-injection.md) · [`request-forgery`](docs/rules/request-forgery.md) · [`secret-in-response`](docs/rules/secret-in-response.md) *(autofix)* · [`logged-secret`](docs/rules/logged-secret.md) · [`guessable-secret`](docs/rules/guessable-secret.md) *(autofix)* · [`unguarded-endpoint`](docs/rules/unguarded-endpoint.md) · [`unchecked-constraints`](docs/rules/unchecked-constraints.md) *(autofix)* · [`shadowed-security-rule`](docs/rules/shadowed-security-rule.md) · [`open-redirect`](docs/rules/open-redirect.md) · [`hardcoded-secret`](docs/rules/hardcoded-secret.md) · [`weak-password-hash`](docs/rules/weak-password-hash.md) · [`disabled-certificate-check`](docs/rules/disabled-certificate-check.md) · [`open-cors`](docs/rules/open-cors.md) · [`unverified-token`](docs/rules/unverified-token.md) · [`xml-external-entities`](docs/rules/xml-external-entities.md) · [`unsafe-deserialization`](docs/rules/unsafe-deserialization.md) · [`missing-owner-check`](docs/rules/missing-owner-check.md) · [`early-exit-comparison`](docs/rules/early-exit-comparison.md) · [`endless-token`](docs/rules/endless-token.md) · [`untrusted-format`](docs/rules/untrusted-format.md) |
| **Hollow layers** (`experimental`) | [`pass-through`](docs/rules/pass-through.md) · [`pass-through-layer`](docs/rules/pass-through-layer.md) · [`single-impl-abstraction`](docs/rules/single-impl-abstraction.md) · [`injected-methods`](docs/rules/injected-methods.md) · [`fake-implementation`](docs/rules/fake-implementation.md) · [`ineffective-annotation`](docs/rules/ineffective-annotation.md) |
| **Dead ends** (`experimental`) | [`test-only-code`](docs/rules/test-only-code.md) · [`unproduced-variant`](docs/rules/unproduced-variant.md) · [`never-assigned-field`](docs/rules/never-assigned-field.md) · [`lossy-copy`](docs/rules/lossy-copy.md) |
| **Copies** (`experimental`) | [`repeated-logic`](docs/rules/repeated-logic.md) |
| **Overwide contracts** (`experimental`) | [`overwide-contract`](docs/rules/overwide-contract.md) *(autofix)* · [`unused-contract-member`](docs/rules/unused-contract-member.md) · [`inert-config-field`](docs/rules/inert-config-field.md) |
| **Error &amp; async** (`experimental`) | [`exception-cause-erasure`](docs/rules/exception-cause-erasure.md) · [`silent-exception`](docs/rules/silent-exception.md) · [`stringly-matched-exception`](docs/rules/stringly-matched-exception.md) · [`blocking-in-async`](docs/rules/blocking-in-async.md) |
| **Tests** (`experimental`) | [`test-without-subject`](docs/rules/test-without-subject.md) · [`skipped-test`](docs/rules/skipped-test.md) |

</details>

## Configuration &amp; suppressions

Zero configuration required. Optional overrides live in `settings.gradle.kts`, `settings.gradle`, or `jakiri.toml`:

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

# Extend built-in Library Models (43 built-in packs)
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

Built-in presets cover JDK, Spring/Web/Data/AI/Retry, Resilience4j/Hystrix/MicroProfile Fault Tolerance, Kora, Jakarta/Javax EE, Micronaut, Quarkus, Vaadin, Bukkit/Paper, Dagger/Guice, Hibernate, MyBatis, jOOQ/Spring JDBC/Flyway/Liquibase/BSON, Jackson, Gson/Moshi, MapStruct, Feign, Retrofit, OkHttp/Apache HttpClient, gRPC, GraphQL, Kafka/RabbitMQ/JMS/SQS/Pulsar/Temporal/Axon/Camel/Redis/Quartz, Reactor/RxJava/Mutiny/Netty/Vert.x, Micrometer/OpenTelemetry, SLF4J/Logback/Log4j/Flogger, Guava, GraalVM Native Image, Picocli/JCommander, Joda-Time, AWS SDK, JUnit/TestNG/Mockito/JMH/Testcontainers/ArchUnit/Cucumber, Gradle/Android, and AutoService/Error Prone/AutoValue/Immutables. Root and member-binding detection uses a positive allowlist so unknown annotations never silently hide dead code, and unit-wide flags (`reflective_serializer`, `di_container`) activate only on modules matching the preset's resolved Gradle coordinates.

</details>

Suppressions always require a reason; bare comments are ignored and unused suppressions are reported as notes and removed by `jakiriFix`:

```java
// jakiri-ignore[unwired-code]: invoked reflectively by plugin host
public class DynamicHook {}

// jakiri-ignore-file[long-file]: cohesive protocol state table
```

`@SuppressWarnings("jakiri:<rule>")` works the same with an adjacent `// <reason>` comment. Adopt gradually on existing builds with `--write-baseline=jakiri-baseline.json` / `--baseline=jakiri-baseline.json` (keyed by symbol, not line number), or emit SARIF 2.1.0 with `--format=sarif --output=build/jakiri.sarif` for GitHub Code Scanning.

---

Part of the [Pfau Labs `#deslop` linters](https://github.com/orgs/PfauLabs/repositories?q=topic:deslop) alongside [`tsuka`](https://github.com/PfauLabs/tsuka) (TypeScript), [`korsai`](https://github.com/PfauLabs/korsai) (Rust), and [`kotachi`](https://github.com/PfauLabs/kotachi) (Kotlin). Development invariants are in [`AGENTS.md`](AGENTS.md). Licensed under [MIT](LICENSE).

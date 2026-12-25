# AGENTS.md — jakiri Engineering Invariants

## Concept & Design Bar

- **Whole-program only:** Every rule should require cross-file/cross-module semantic information or whole-program liveness. Leave single-file style and local bugs to `javac -Xlint`, Error Prone, and Checkstyle.
- **Bugs:** Rules of the category `Bugs` build on `io.pfaulabs.deslop.jvm.flow` in `deslop-jvm-core`, which follows values, exceptions, locks and resources between methods. Some of what they find is within one method, which is fine as long as Error Prone and NullAway do not find it. Each has a sample program in `engine/src/test/resources/bugs/`. Classes of frameworks that the samples need go into `bug-libraries.txt`. A rule with a fix has a program in `bug-fixes/`, before and after. Only offer a fix if there is one clear way to correct the bug.
- **Precision over recall:** New behavioral rules start in `experimental` and graduate to `slop` only after achieving `>= 0.80` precision over `>= 30` hand-labeled corpus findings (`scripts/corpus/precision.py`).
- **No partial results:** Compiler errors or stale Gradle models abort immediately with exit code `2`.
- **Actionable diagnostics:** Every finding includes location, `= evidence:`, concrete `= fix:`, `= legit if:`, stable line-free `fingerprint`, and `docs_url`.

## Repository Invariants

1. **Module boundary:** Only `:semantic` may import `com.sun.source.*`, `javax.tools.*`, or `javax.lang.model.*`. `:engine` consumes pointer-free `Facts.ProgramFacts`; the language-neutral code model and its analyses are in `deslop-jvm-core` (`io.pfaulabs.deslop.jvm.flow`), and `-PlocalCore` builds against a checkout of it next to this one; `:cli` is a thin CLI wrapper around `:engine`; `:jakiri-gradle-plugin`, `:jakiri-maven-plugin` (Maven 3), and `:jakiri-maven4-plugin` (Maven 4, sharing `:jakiri-maven-common`) bundle `:engine`, `:semantic`, `:engine-api`, and `deslop-jvm-core` without depending on `:cli`. Enforced by `ModuleBoundaryAndDeterminismTest`.
2. **Determinism:** Use `TreeMap`, `TreeSet`, and explicit sorting everywhere in main sources. `HashMap`/`HashSet` are forbidden unless explicitly annotated `// determinism: lookup only`. Enforced by `ModuleBoundaryAndDeterminismTest`.
3. **Zero third-party runtime dependencies:** `:engine-api`, `:semantic`, `:engine`, and `:cli` compile with `-Xlint:all -Werror` on Java 21 (`--release 21`) with zero third-party runtime dependencies (only internal zero-dep `io.pfaulabs:deslop-jvm-core`). JSpecify and Lombok are `compileOnly` / `annotationProcessor` only.
4. **Nullability & static analysis:** Every main source package (`src/main/java/...`) must declare `package-info.java` annotated with `@NullMarked` (JSpecify). All modules compile with strict Error Prone + NullAway (`ERROR` mode, `jspecifyMode = true`) across main and test sources — never add `@SuppressWarnings("NullAway")`; fix nullability contracts cleanly instead. Enforced by `ModuleBoundaryAndDeterminismTest`. CI also runs JetBrains Qodana (`qodana-jvm-community`, `qodana.recommended` profile via `qodana.yaml`) with a zero-findings gate.
5. **Never touch analyzed projects:** Build files, lockfiles, and project roots of analyzed projects and corpus repos remain untouched. Crash dumps and temp init scripts go under `$TMPDIR` or build dirs.
6. **No environment leakage:** Launchers unset `JAKIRI_OPTS` and `JAKIRI_JAVA_HOME`; `GradleModelLoader` strips all `JAKIRI_*` variables before spawning Gradle.
7. **Single rule registry:** `Rules.ALL` drives `--help`, config validation, JSON, SARIF, and `docs/rules/<rule>.md`. Every rule must have a matching docs page verified by `RulesAndDocsTest`.
8. **Code style:** Use `var` for local variables where the RHS type is obvious, Java `record` for immutable data carriers, and Lombok (`@UtilityClass`, `@AllArgsConstructor`, `@Builder`, etc.) where it eliminates boilerplate. Formatting is enforced by Spotless (`palantir-java-format`, 4 spaces, no wildcard imports) during `./gradlew check` — run `./gradlew spotlessApply` to auto-format. Doc comments are Markdown (`///`, JEP 467), never `/** */`; keep their lines under 115 characters, since the formatter breaks longer ones. `javadoc` runs on JDK 25, since older ones do not see them.
9. **Release & changelog discipline:** Feature and bugfix PRs append user-facing bullets under `## [Unreleased]` in `CHANGELOG.md`. Never bump versions or cut release headings manually; `.github/workflows/release.yml` owns releases.

## Verification

```sh
./gradlew check :cli:installDist
./cli/build/install/jakiri/bin/jakiri check .
CI=true qodana scan --within-docker=true --print-problems --no-statistics
```

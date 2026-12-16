# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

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

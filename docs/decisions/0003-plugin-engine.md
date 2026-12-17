# 0003: Gradle plugin and engine isolation

Status: accepted (2026-12-16)

## Decision

- `JakiriPlugin` is a Gradle `Settings` plugin (`id("io.pfaulabs.jakiri")`) applied in `settings.gradle(.kts)`.
- Because jakiri has zero external runtime dependencies (~150 KB total across `engine`, `semantic`, and `engine-api`), the plugin JAR embeds the engine JARs as opaque resources under `io/pfaulabs/jakiri/engine/` rather than downloading an archive from GitHub Releases at runtime. This makes the plugin work completely `--offline` and behind air-gapped Maven/Artifactory mirrors, with zero dependency on `:cli`.
- A `ValueSource` (`BundledRuntimeSource`) unpacks `jakiri-model.init.gradle` and `lib/*.jar` into `~/.gradle/jakiri/<version>/` on demand without invalidating Gradle's Configuration Cache.
- Project discovery uses `settingsEvaluated` + `ProjectDescriptor`, and task registration uses `gradle.lifecycle.beforeProject(IsolatedAction)` for full Isolated Projects compatibility.
- Analysis executes inside `WorkerExecutor.processIsolation(...)` via `JakiriWork`, loading the JARs listed in `manifest.txt` behind an `ApiOnlyClassLoader` whose parent exposes only the JDK platform classloader and `io.pfaulabs.jakiri.api.*`.
- Gradle reserves `--profile` and `--dry-run`, so the tasks expose `--rule-profile` and `--preview` (plus `--output` on `jakiriCheck`).

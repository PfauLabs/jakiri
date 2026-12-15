# 0002: Implementation language and distribution

Status: accepted (2026-12-16)

## Decision

- **Language & floor:** Pure **Java 21** (`--release 21`, `-Xlint:all -Werror`), zero external runtime dependencies. Requires **JDK 21+** at runtime (checked up front by launchers and `install.sh`).
- **Artifacts:** Platform-independent `jakiri-<version>.tar.gz` and `jakiri-<version>.zip` built with reproducible file order and zero timestamps: `bin/jakiri`, `bin/jakiri.bat`, `lib/*.jar` (including `jakiri-classpath.jar` pathing JAR), `LICENSE`, `README.md`.
- **Custom launchers:** Fixed-order classpath (never `lib/*`), Java 21+ validation (exit `2`), `-XX:ErrorFile=${TMPDIR}/jakiri-hs_err_pid%p.log`, TTY detection via `-Djakiri.stdout.tty`/`-Djakiri.stderr.tty`, and explicit `unset JAKIRI_OPTS JAKIRI_JAVA_HOME` before `exec` so nothing leaks into child Gradle processes.
- **Channels:** GitHub Releases (`tar.gz`, `zip`, `SHA256SUMS.txt`, `install.sh`), POSIX `install.sh` (resolving latest release via HTTP redirect, verifying SHA-256, marking install dirs with `.jakiri-install`), Homebrew (`OneMoreLint/homebrew-tap`, `Formula/jakiri.rb` using `KOTACHI`-style `JAKIRI_JAVA_HOME`), and Gradle Plugin Portal (`io.github.onemorelint.jakiri`).

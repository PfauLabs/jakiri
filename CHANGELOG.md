# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Fixed

- `lock-order`, `call-under-lock` and the other rules that follow calls no longer take a task for one that runs at once if it goes to an executor through a function such as `this::schedule` or `executor::execute`, or only into a queue ([#114](https://github.com/PfauLabs/jakiri/issues/114)).

## [0.11.0] - 2026-12-28

### Added

- `jakiri check --since origin/main` reports only the findings that a branch adds, also those in files that it did not touch. The GitHub Action has the input `since` for Gradle builds without the jakiri plugin. The JSON has the number of hidden findings in `preexisting`.

### Changed

- Repeated runs are faster in projects with Java and Kotlin or Groovy. The cache now looks at what is in their compiled classes, and not at when they were built. It also works after a project has moved to another directory.

### Fixed

- `silent-exception` accepts a `catch` of Kafka's `WakeupException` that calls `wakeup()` on the same consumer again ([#109](https://github.com/PfauLabs/jakiri/issues/109)).
- `silent-exception` no longer asks to restore the interrupt in a lambda that is the whole body of a thread, if the `catch` hands the exception on and the thread then ends ([#110](https://github.com/PfauLabs/jakiri/issues/110)).

## [0.10.1] - 2026-12-26

### Changed

- Repeated runs are faster in projects such as JUnit, whose build writes the time into its jars. The cache now looks at what is in these jars, and not at when they were built.
- Large projects are checked faster: four of the slowest rules run next to the others.

### Fixed

- `write-after-commit`, `read-only-write`, `stale-cache` and `commit-on-exception` no longer take a read for a write because the method around it is called `created` or `updateReport`. They recognize a `@Modifying` query under any name, and a change that comes after a read ([#95](https://github.com/PfauLabs/jakiri/issues/95)).
- On Windows, reads in generated code such as that of MapStruct are no longer lost, which led to false findings of `unread-property` ([#96](https://github.com/PfauLabs/jakiri/issues/96)).
- `read-only-write` reports a change that many read-only methods lead to once, where it is made.
- `unread-property` knows that a handler which returns `List<?>` or `Map<String, ?>` sends the objects in it ([#97](https://github.com/PfauLabs/jakiri/issues/97)).
- `lombok-standard-methods` leaves a `toString` alone that masks or omits a field, which `@ToString` would print ([#98](https://github.com/PfauLabs/jakiri/issues/98)).
- `lost-thread-context` leaves out a fallback under `if (user == null)` if the task passes a new object ([#99](https://github.com/PfauLabs/jakiri/issues/99)).
- `secret-in-response` accepts classes that show a new secret once, such as `ApiTokenCreated` or `ApiTokenWithSecret` ([#100](https://github.com/PfauLabs/jakiri/issues/100)).
- `missing-timeout` recognizes files of the program that come from `getResources` or from an object that holds their address ([#101](https://github.com/PfauLabs/jakiri/issues/101)), also if it gets there through the parameter of a method ([#106](https://github.com/PfauLabs/jakiri/issues/106)).
- `silent-exception` accepts an `InterruptedException` in a loop that a flag stops, where the old advice led to a loop without a pause ([#102](https://github.com/PfauLabs/jakiri/issues/102)), also if the pause is in another `catch` of the loop ([#107](https://github.com/PfauLabs/jakiri/issues/107)), and an exception that reports itself, as in `e.printError(environment)` ([#103](https://github.com/PfauLabs/jakiri/issues/103)).

## [0.10.0] - 2026-12-25

### Added

- The output ends with the five findings that matter most, such as holes in the security and lost data, before the number of findings. The JSON has an `impact` for each finding: `high`, `medium` or `low`.
- 11 rules for mistakes that nobody notices until it is too late, for Spring, JPA and reactive applications (experimental):
  - `unknown-config-key`: a key in `application.yml` or `application.properties` that your `@ConfigurationProperties` class does not have. It names the right key or the right place if there is one. A comment `# jakiri-ignore[unknown-config-key]: <reason>` above the key keeps it quiet.
  - `shadowed-security-rule`: a path in the Spring Security configuration whose rule never applies, since a wider path comes first.
  - `write-after-commit`: a change through JPA in a `@TransactionalEventListener` or `afterCommit()`, which nothing commits.
  - `lazy-outside-transaction`: a lazy JPA relation that is used in a scheduled task or a listener without a session.
  - `cascade-to-shared`: a `@ManyToMany` relation that deletes what other objects still use. `jakiri fix` narrows the cascade.
  - `call-under-lock`: a request to another server, or a pause, under a lock that all requests need.
  - `blocked-event-loop`: a handler on WebFlux or Quarkus that waits, be it several methods away.
  - `open-redirect`: text from a request decides which page the browser opens next.
  - `hardcoded-secret`: a password or key that is written into the code.
  - `weak-password-hash`: a password behind MD5, SHA-1 or SHA-256.
  - `disabled-certificate-check`: code that accepts any TLS certificate.
- 17 more rules (experimental):
  - `lock-before-commit`: a lock or a `synchronized` method that ends before the transaction with its change commits.
  - `rollback-despite-catch`: an exception that the code catches after it has doomed the transaction, so that the commit throws `UnexpectedRollbackException`.
  - `missing-modifying`: an `update` or `delete` in a `@Query` without `@Modifying`. `jakiri fix` adds it.
  - `update-without-transaction`: a call of such a query, or of `deleteBy...`, that no transaction is open for.
  - `in-memory-paging`: a query for one page that also fetches a collection, so that Hibernate loads the whole table.
  - `modified-cache`: a change of an object that a cache hands out to everyone.
  - `stale-cache`: a cache that nothing empties, although a request changes the data behind it.
  - `endless-relation`: two entities that point at each other and end up in JSON, or in the methods of `@Data`.
  - `leftover-thread-local`: a `ThreadLocal` that keeps the data of one request for the next one.
  - `shared-request-state`: a field of a controller or service that carries the data of a request.
  - `wrong-date-pattern`: `hh` for `HH`, `mm` for `MM` and the like, also through helpers and in `@JsonFormat`. `jakiri fix` corrects them.
  - `blocked-scheduler`: a `@Scheduled` method that waits for another server on the one thread that all of them share.
  - `leftover-temp-file`: a temporary file that nothing deletes.
  - `open-cors`: every origin is allowed, along with cookies.
  - `unverified-token`: a JWT from a request that is decoded and never verified.
  - `xml-external-entities` and `unsafe-deserialization`: XML and serialized objects from outside.
- 12 rules that compare your code with what is around it: database keys, templates, message files, caches and other programs (experimental):
  - `missing-owner-check`: a request that gets to any record by its number, although other code compares the owner.
  - `racy-insert`: a row that two requests at once can insert twice, since the table has no unique key. jakiri reads the keys from your `.sql` files.
  - `replace-without-transaction`: old rows that are deleted before the new ones are inserted, without a transaction. `jakiri fix` adds `@Transactional`.
  - `stuck-process`: an external program that can hang forever, because the output is read too late or the timeout starts too late.
  - `unchecked-status`: an error page of a server that is taken for the data.
  - `missed-eviction`: a `@CacheEvict` whose key no entry can have.
  - `unheard-event`: an event that nothing listens to.
  - `unknown-variable`: a name in `@Cacheable`, `@PreAuthorize` or the like that is no parameter, and a `@PathVariable` that is not in the path.
  - `missing-template` and `missing-message`: a page or a text that the code names and that no file has.
  - `early-exit-comparison`: a key or signature that is compared with `equals`.
  - `endless-token`: a signed token that never expires.
- `untrusted-format` (experimental): text from a request or from the chat of a Bukkit server that is read as a format string, so that a `%` in it throws.
- `incomplete-cache-key` also looks at `computeIfAbsent` and at `get` of Caffeine and Guava, and names a caller that gets the value of another one.
- `query-in-loop` finds lazy JPA relations that a loop loads one by one, be it in a method that it calls.
- `ineffective-annotation` also looks at `@PreAuthorize`, `@Secured` and the like: rights that nothing checks because `@EnableMethodSecurity` is missing, or because the method is only called on `this`.

### Changed

- `query-in-loop` and `missing-timeout` are no longer experimental. On repositories that they had not seen, 87% and 98% of their findings are right, so they are a part of `--profile slop` now.

### Fixed

- Entry points are found if a class of a library stands between them and the framework, as in `MyPlugin extends TeamPlugin` with a `TeamPlugin extends JavaPlugin` from a jar. Until now `unwired-code` took the plugin and all that only it starts for dead. The same goes for filters, listeners and other base classes.
- `unwired-code` leaves out `getHandlerList` in events of Bukkit, which the server calls by its name.
- Classes that the generator of MyBatis has written (`UserExample`) count as generated even without a comment that says so. In one shop they made up 9,500 of 9,800 findings.
- `xml-external-entities` and `unsafe-deserialization` no longer stay silent because a class nearby has `Entity` in its name, and report each parser once.
- `leftover-thread-local` finds a map that is filled with the data of a request.
- `secret-in-response` looks at records as well. It leaves out classes that are there to show a new password, such as `PasswordResetResult`, and `impossible-condition` the first half of `c >= 0 && c <= 127`.
- The Maven plugins keep the classpath and the annotation processors in the order of Maven. Until now they were sorted by name, so MapStruct ran before Lombok in some projects, and jakiri ended with errors such as `Unknown property` that the build itself does not have.
- Projects that take an annotation processor from the classpath, such as Hibernate's, no longer end with a `NoClassDefFoundError`, and a processor that asks for a file of an earlier run gets told that there is none.
- The rules on transactions, caches and access rights also see an annotation such as `@Transactional` on the method of an interface.
- `request-forgery` and `path-traversal` no longer report an address or path that starts with fixed text and only gets longer in a variable, and `request-forgery` understands a comparison of the host.
- `inconsistent-lock` no longer takes the locks of a map, one for each key, for a single lock.
- `install.ps1` no longer replaces variables such as `%JAVA_HOME%` in the user's `PATH` with their current values.

## [0.9.0] - 2026-12-25

### Added

- 15 rules for bugs (experimental). They follow values, exceptions, locks and open files from method to method, and leave out what Error Prone and NullAway already find:
  - `unprotected-schedule`: a periodic task that one exception stops for good.
  - `unclosed-resource`: a file, connection or thread pool that nothing closes, or that stays open when a call fails.
  - `incomplete-mapping`: a method that copies an object to another type or through a builder and misses a property that both have.
  - `impossible-condition`: a condition that is never true, or always.
  - `unused-result`: a call that only computes a value nobody uses.
  - `immutable-modified`: a change of a collection that another method made with `List.of` or the like.
  - `modified-while-iterating`: a loop that calls a method which changes the collection it goes over.
  - `inconsistent-lock`: a field that is changed without the lock that guards it elsewhere.
  - `lock-order`: two locks that are taken in both orders.
  - `lost-update`: a value read from a `ConcurrentHashMap` or `AtomicInteger`, changed, and written back in a second step.
  - `stale-flag`: a loop that waits for a field without `volatile`.
  - `wrong-delegate`: a wrapper method that calls another method of the wrapped object than its name says.
  - `exact-class-key`: a map that is asked for `getClass()` and has no entry for a subclass.
  - `log-placeholders`: a log message with more or fewer `{}` than values.
  - `wrong-argument-checked`: a check of one parameter with a message about another.
- 26 rules for the bugs that web applications have (experimental), for Spring, Jakarta EE, Quarkus and Micronaut. They know which methods run for a request, which objects all requests share, and which calls ask a database or another server:
  - `query-in-loop`: one query for each element of a loop, also through getters.
  - `missing-timeout`: a request that may wait forever.
  - `call-in-transaction`: a transaction that waits for another server.
  - `commit-on-exception`: half of the work stays after a checked exception.
  - `read-only-write`: a change in a read-only transaction.
  - `shared-unsafe-object`: a `SimpleDateFormat` or `HashMap` that requests share.
  - `lost-thread-context`: the logged-in user, asked for in another thread.
  - `unsubscribed-publisher`: a `Mono` that never runs.
  - `growing-collection`: a map that requests fill and nothing empties.
  - `load-all`: a whole table to keep a few rows.
  - `incomplete-cache-key`: a cached result that goes to the wrong caller.
  - `sql-injection`: text from a request in an SQL statement.
  - `path-traversal`: text from a request or an archive decides which file is read or written.
  - `command-injection`: text from a request in a command or script.
  - `request-forgery`: text from a request decides which server is asked.
  - `secret-in-response`: a password in the JSON.
  - `logged-secret`: a password or key in the log.
  - `guessable-secret`: a token made with `Random`.
  - `unguarded-endpoint`: the one handler without `@PreAuthorize`.
  - `unchecked-constraints`: `@NotNull` without `@Valid`.
  - `unrounded-division`: `BigDecimal.divide` that throws for 1 / 3.
  - `never-equal-comparator`: a comparator that never returns 0.
  - `identity-lookup`: a lookup with a new object of a class without `equals`.
  - `endless-recursion`: methods that call each other in a circle.
  - `uninjected-instance`: `new` for a class whose fields the framework fills.
  - `crossed-mapping`: `setCity(getStreet())`.
- `jakiri fix` corrects 16 of the bug rules where there is one clear fix, such as `try (...)` for a file that stays open, `volatile` for a flag, or `@Valid` for a request body. It adds the imports, and like all fixes these are only written if the project still compiles. Unlike the other fixes they change what the program does, so look at them before you commit.

### Changed

- The cache of analyzed sources is about a quarter larger. The first run after the upgrade fills it again.

### Fixed

- `jakiri fix` no longer removes an import that only a Markdown doc comment (`///`) links to.
- A Markdown doc comment above `@SuppressWarnings("jakiri:...")` no longer counts as the reason for it.

## [0.8.0] - 2026-12-24

### Added

- `repeated-logic` (experimental): methods that are the same but for a few places, code that writes out what an existing method does, and statements that several methods share. The finding names each difference and says where the shared method can live.

### Changed

- `semantic-clone` finds more copies, so a build that was green may fail after the upgrade: short methods with enough code in one or two statements, copies that call copies of each other's helpers or constants, and recursive methods. `this.x` and `x`, or a branch with and without braces, are the same code now.
- The GitHub Action is called `jakiri-lint` in the Marketplace. `uses: PfauLabs/jakiri@v<version>` stays the same.

### Fixed

- `semantic-clone` no longer takes `break` for `break outer`, `new int[3]` for `new int[] {3}`, `Outer.this` for `this`, or a `synchronized` method for a plain one, and leaves `main` methods alone.
- `semantic-clone` no longer proposes to remove a method that a subclass overrides or that has an annotation such as `@GetMapping`.

## [0.7.1] - 2026-12-24

### Added

- GitHub Action: `uses: PfauLabs/jakiri@v<version>` checks a Gradle or Maven build and annotates the pull request. It runs the jakiri plugin of the build if there is one, and otherwise that version of jakiri. It takes `path`, `profile`, `only`, `ignore`, `baseline`, `sarif` and `fail-on-findings`.

### Fixed

- The public API of a module that a published one exposes, through a Gradle `api` or `compileOnly` project dependency or a Maven dependency of `compile` or `provided` scope, is no longer reported as dead or too visible, and `jakiri fix` no longer deletes it.
- Maven: a main class in the jar manifest or in `exec-maven-plugin` no longer makes a published library an application. An application is a deployed module that `maven-shade-plugin` or `maven-assembly-plugin` packs into a runnable jar, unless a Maven Central publishing plugin is active in its build.
- Gradle: modules with the `ivy-publish` plugin count as published.
- `injected-methods` skips public constructors of published modules.

## [0.7.0] - 2026-12-22

### Added

- Nine rules, two in `slop` (`constant-parameter`, `unread-property`) and seven in `experimental`, found by studying agent-written repositories and bug fixes in open-source Java projects:
  - `constant-parameter`: parameters a method branches on that have the same constant value at every call in the build, followed through methods that only pass them on.
  - `unproduced-variant`: enum constants, classes and exceptions that production code checks for and never produces.
  - `test-only-code`: production classes and methods that only tests use, which `unwired-code` keeps alive.
  - `unread-property`: record components and Lombok fields that production code fills in and never reads.
  - `never-assigned-field`: fields that production code reads while nothing in the build assigns them.
  - `lossy-copy`: copy constructors and copy methods that miss a property production code sets and reads.
  - `ineffective-annotation`: Spring annotations that never take effect, because every call is on `this` or because nothing declares the matching `@Enable...`.
  - `test-without-subject`: tests that never reach production code.
  - `skipped-test`: tests that JUnit Jupiter or Maven passes over while the build stays green. The Maven plugins now read which classes Surefire and Failsafe select.
- `scripts/corpus/heldout`: labels for repositories that the rules were not tuned on, which `precision.py` shows apart from the corpus.

### Changed

- Bump the unit cache format to v19.

### Fixed

- Maven modules that publish from a release profile (`central-publishing-maven-plugin` or `nexus-staging-maven-plugin`) count as published libraries, so their public API is no longer reported as dead or too visible.
- JavaFX `@FXML` handlers and fields count as entry points.
- Type arguments with a type annotation, such as `List<@Valid Order>`, are no longer lost, so what a serialized or injected type holds is recognized.

## [0.6.1] - 2026-12-21

### Changed

- Upgrade `io.pfaulabs:deslop-jvm-core` to `0.1.6` (adds built-in GraalVM Native Image `graalvm.toml` model pack, `META-INF/native-image/**` `jni-config.json` / `reflect-config.json` / `reachability-metadata.json` member scanning wired into `unwired-code` and `write-only-state`, and narrowed Netty `async_handler_supertypes`).

### Fixed

- Maven plugins & JPMS/MR-JAR builds: resolve `<annotationProcessorPaths>` transitively in `jakiri-maven-plugin` and `jakiri-maven4-plugin` (fixing multi-artifact processors like `vertx-codegen`); collect Maven 3/4 `<compileSourceRoots>` multi-release overlay executions (e.g., `src/main/java11` / `src/main/java21`), emit resource-only units for native modules carrying `META-INF/native-image/**`, record consumer sibling reactor GAVs in `externalArtifacts` for reflective-serializer detection, and pass `--patch-module` (deduplicating build-file `--patch-module` args) for in-module JPMS tests and MR-JAR overlays (`jackson-databind`, `jsoup`, `vertx`).
- `unwired-code` & `overwide-visibility`: track JLS §8.4.8.1 inherited-interface-implementation override edges (`class Sub extends Base implements Iface`), JLS §8.4.8.3 static method hiding (protecting visibility without keeping dead statics live), `MethodHandles.Lookup.findStatic`/`findVirtual`/`findSpecial`, `java.io.Externalizable` public no-arg constructors, live-class `native` methods and concrete return-type constructors, and `package-info.java`/`module-info.java` annotations (bumping unit cache format to v17).
- `pass-through`, `write-only-state`, `fake-implementation` & `semantic-clone`: exempt `super.m()` override bypasses, cross-package `protected` visibility bridges, `sun.*`/`jdk.internal.*`/`com.sun.*` isolation facades, and multi-field 0-arg domain-named non-`public` field delegations; exempt `jdk.jfr.Event` instance fields, `Atomic*FieldUpdater` handles, field-level `@SuppressWarnings("unused"|"FieldCanBeLocal")`, and `Serializable` `readResolve()` proxies; inspect concatenated/formatted `UnsupportedOperationException` messages and exempt JDK boot-package (`java.*`/`jdk.*`) compile stubs, `@Deprecated` tombstones, and `@Override`-only bare-UOE helpers; prefer non-`@Deprecated` canonicals and advise delegating published API clones.
- `blocking-in-async`, `silent-exception`, `stringly-matched-exception` & `time-in-test`: push `async_callback_owners` context only on deferred callback arguments and restrict Netty `io.netty.channel.*` handler matching to `ChannelHandler` subtypes; recognize sneaky-throw rethrow helpers, static-imported `currentThread().interrupt()`, observable method calls in catch `return`/local initializers, `IllegalCharsetNameException`/`UnsupportedCharsetException`, reflective multi-catch companions, and single-cast `ClassCastException` probes; skip external/JDK static callees in `stringly-matched-exception`; exempt `System.currentTimeMillis()` polling-loop deadlines, Maven Failsafe `*IT`/`IT*`/`*ITCase` suites, `assertNotNull`/`assertNull`, and 1+ arg `toInstant` helpers.

## [0.6.0] - 2026-12-21

### Added

- Add native Maven 3 (`io.pfaulabs:jakiri-maven-plugin`) and Maven 4 (`io.pfaulabs:jakiri-maven4-plugin`) plugins published to Maven Central with `jakiri:check`, `jakiri:fix`, and `jakiri:baseline` goals, full reactor dependency resolution without prior `mvn install`, Maven 4 `<sources>` multi-release `<targetVersion>` units, and `processor`/`classpath-processor`/`modular-processor` support.
- Update standalone CLI error message on `pom.xml` projects to point directly to the Maven 3 and Maven 4 plugins.

## [0.5.8] - 2026-12-21

### Added

- Add standalone PowerShell Windows installer (`install.ps1`) with Java 21+ check, SHA-256 verification against `SHA256SUMS.txt`, and automatic user `PATH` setup.

### Fixed

- `unwired-code` & `overwide-visibility`: preserve `public`/`protected` members of package-private supertypes re-exported by published subclasses/sub-interfaces, track `VarHandle`/`ConstantBootstraps`/`Atomic*FieldUpdater`/`Class.get[Declared]Field` reflective field accesses and implicit `record` component interface overrides, keep `@JsonIgnoreProperties`/`@JsonTypeInfo`/cross-module reflective DTO accessors and `@ConfigurationProperties`/bound-field (`@Mixin`) types safe from destructive narrowing/deletion, withhold `DeleteDecl` on impure field initializers and sole/throwing utility constructors, and treat executable Spring Boot (`bootJar`/`bootWar`) apps applying `maven-publish` without `java-library` as closed-world.
- `silent-exception`: catch broad-exception fallback catches that log without passing the throwable, recognize `logging`/`api.logging()` logger receivers, exempt pure-cleanup empty catches and console-reporting cleanup/CLI `main` returns, recognize error-reporting call arguments (`HttpServletResponse`, `RoutingContext`, `*.error(...)`), support trailing same-line intent comments, inverted parse probes, and standard JDK probe exceptions (`InvalidPathException`, `MissingResourceException`, `ClosedWatchServiceException`, `ClosedSelectorException`, and probe-scoped `UnknownHostException`/`ArithmeticException`).
- `single-impl-abstraction`: fix dead `isSealed()` guard on interfaces/abstract classes (bumping unit cache format to v16) and skip JVM cache-line false-sharing padding hierarchies.
- `class-could-be-record` & `lombok-constructor`: skip non-`final` published library classes, array-component classes, and constructors declaring `throws` clauses.
- `write-only-state`, `blocking-in-async`, `injected-methods`, `time-in-test` & Gradle source sets: unwrap `Objects.requireNonNull`/Guava/Commons null-checks for `ALIAS_WRITE`, handle anonymous inner classes in `CompletableFuture.allOf(...).thenApply(...)` and `time-in-test` worker tasks, skip `private` self-callback method references in `injected-methods`, classify `jmh`/`jcstress`/`benchmark`/`gatling`/`fuzz` source sets as non-production harnesses, and exempt `for`-loop compound polling conditions, polling `System.nanoTime()` deadlines, method-ref-only sleep helpers, and `main()`-only test harnesses in `time-in-test`.

## [0.5.7] - 2026-12-19

### Added

- Add `injected-methods` (`experimental`) rule detecting constructors that inject two or more methods of the same collaborator instance as separate function-typed parameters (`link::ready`, `link::send`, or pure forwarding lambdas) at every production call site (bumping unit cache format to v15).

## [0.5.6] - 2026-12-18

### Changed

- Eliminate `jakiri fix` post-verification re-extraction recompiles and speed up multi-round peeling: merge extracted `UnitFacts` and per-file string literals in-memory after partial unit compiles (bumping unit cache format to v14), retain per-unit checkpoints for upstream units that pass when a downstream unit (such as `test`) fails, narrow annotation-processor fallback to files referenced by `generated/` outputs instead of disabling partial compiles for the whole unit, and report `units=Np/Mf` and `files=X/Y` counters in `--timings`.

## [0.5.5] - 2026-12-18

### Changed

- Speed up `jakiri fix` further on large single-module and multi-module builds: add file-level incremental verification in `JavacExtractor.Session` (compiling only edited files and their intra-/cross-unit dependents against in-memory checkpoint bytecode, with full-unit `reextract` verification before writing to disk), prioritize constructor-affecting candidates when peeling constructor-signature errors, and skip redundant retries for edits outside the error file or pure visibility/nullability narrowings.
- Upgrade `io.pfaulabs:deslop-jvm-core` to `0.1.5` and resolve it directly from Maven Central (removing the custom GitHub Pages Maven repository).

### Fixed

- Exclude `package-info.java` and `module-info.java` descriptors from `wide-directory` file counts.

## [0.5.4] - 2026-12-18

### Changed

- Upgrade `io.pfaulabs:deslop-jvm-core` to `0.1.4` (refined Kora model classifications, hardened TOML/bytecode/resource scanners, and JSpecify `@NullMarked` bytecode nullability annotations).

### Fixed

- Fix JDK 22+ interactive TTY color detection in CLI (`Console.isTerminal()`), record value equality in `LombokConstructorRule`, null exception-message handling in `JavacExtractor.Session`, and corrupt-cache resilience + enum-name serialization in `UnitFactsCodec` (bumped unit cache format to v13), discovered after enabling strict Error Prone (`2.54.0`) and NullAway (`0.14.4`, JSpecify mode) across all modules.

## [0.5.3] - 2026-12-18

### Added

- Add `--timings` flag to CLI (`jakiri check`/`jakiri fix`) and Gradle tasks (`jakiriCheck`/`jakiriFix`) to print per-phase wall-clock timings (`model`, `extract`, `analyze`, `verify` compile/peel/bisect/retry counts, `reextract`, and `total`) to `stderr`.

### Fixed

- Harden determinism and correctness across analysis and autofix: order-independent evidence/key selection in `package-cycle`, `overwide-visibility`, and `stringly-matched-exception`; exact property-key matching in `inert-config-field`; element-based catch-variable tracking and union-type `TreePath` resolution in `silent-exception`/`exception-cause-erasure`; thread-safe `CloneFingerprinter` hashing; preserved file charsets during `jakiri fix`; drained `git check-ignore` output in worktree checks; unit dependency hashing and bounded stream reads in `UnitCache`/`UnitFactsCodec`; and replaced `ObjectInputStream` worker IPC in `:jakiri-gradle-plugin` with length-prefixed UTF-8 framing while fixing `URLClassLoader` eviction on runtime reload.
- Eliminate the split `io.pfaulabs.jakiri` package between `:cli` and `:engine`, validate `--format` on `jakiri fix`, and reject overly nested JSON inputs (`MAX_DEPTH = 256`) and non-ASCII JSON digits.

### Changed

- Speed up `jakiri fix` by up to ~7x on large Lombok/Spring projects with constructor/method signature mismatches: expand strict diagnostic matching in `FixVerifier` (`constructor/method ... cannot be applied`, `no suitable constructor/method`, `does not override abstract method`), always prefer surgical strict peeling over wide token peeling, short-circuit single-suspect rollbacks without recompiling, skip irrelevant retries, reuse passing `diagnoseAndCommit` `UnitFacts` to eliminate the redundant final `reextract` compilation, and run sequential unit chains (`main -> test`) directly without spawning per-compile worker pools.
- Refactor `:semantic`, `:engine`, `:engine-api`, `:cli`, and `:jakiri-gradle-plugin` into smaller cohesive units with Java 21 sealed types, records, pattern-matching `switch`, single-source-of-truth rule dispatch in `Analyzer`, and zero self-dogfooding findings.

## [0.5.2] - 2026-12-17

### Changed

- Speed up `jakiri fix` by 10x–50x on large codebases with compilation-breaking candidates via error-guided suspect peeling (identifying broken candidates directly from `javac` diagnostics before falling back to binary search), incremental `Session` bytecode checkpointing across modules (`diagnoseAndCommit`), and skipping redundant retry passes for candidates not unblocked by later kept edits.

### Fixed

- Prune newly-unused single-type and single-static `import` statements from files edited by `jakiri fix` (preserving wildcard imports, Javadoc references, and pre-existing unused imports), allowing dead types whose last references were deleted in the same run to be removed cleanly without breaking compilation or formatter checks (#56).
- Stop treating processor-synthesized field writes inside Lombok-generated constructors/setters (such as `@RequiredArgsConstructor`) as deletable source statements in `write-only-state`, so `jakiri fix` no longer deletes `@RequiredArgsConstructor` itself — DI-only beans now auto-fix cleanly and caller-constructed classes roll back with the real constructor signature mismatch error (#57).

## [0.5.1] - 2026-12-17

### Fixed

- Upgrade `io.pfaulabs:deslop-jvm-core` to `0.1.2` and scan only `JAVA_SIBLING_EXTENSIONS` (`.kt`, `.kts`, `.groovy`, `.scala`) inside `otherSourceDirs`, so Java modules applying the Kotlin Gradle plugin with its default `src/main/java` source-dir overlap no longer treat Java files as cross-language references to themselves (#43).
- Wire lazy `externalFiles(...).buildDependencies` for resolved compile/test/AP classpaths in `jakiri-model.init.gradle` so task-produced classpath jars (`files(...).builtBy(...)`, e.g. `paperweightUserdevSetup`) are built before `javac` runs without triggering intra-build `compileJava` or breaking Gradle Isolated Projects (#49).
- Decide `semantic-clone` conflicting external dependency checks per clone pair from the actual external JAR/class origins referenced by each clone's header and body instead of skipping the entire module pair (#44).
- Fix `overwide-visibility` to propagate cross-package exposure only through genuinely cross-package-exposed `public`/`protected` members (never package-private or narrowable members) (#45), check `public abstract class` and `public enum` with constant bodies while keeping abstract methods and cross-package-subclassed types exempt (#50), and stop letting nullability, compiler, static-analysis, or non-framework Lombok annotations silence visibility checks (#51).
- Ignore processor-synthesized `@SuppressWarnings` annotations (such as Lombok `@UtilityClass`'s generated constructor `@SuppressWarnings("all")`) so `@UtilityClass` members are no longer falsely rooted across `unwired-code`, `overwide-contract`, and `overwide-visibility` (#47).
- Restore `write-only-state` detection for Guava `Cache`/`LoadingCache` and Caffeine `Cache`/`LoadingCache`/`AsyncCache` fields mutated via `put`/`putAll`/`invalidate` without reads (#48).
- Tighten `silent-exception` collaborator checks so state-cleanup calls like `this.cache.clear()` do not count as reporting the error (#46), restrict `run()`/lambda message-only-log boundary exemptions to actual `Runnable.run`/`Thread.run`/`Callable.call` overrides and executor/thread task lambdas (#52), and recognize `CompletableFuture.completedFuture(<fallback>)` / `completedStage(<fallback>)` as fallback returns (#53).

## [0.5.0] - 2026-12-17

### Added

- Declarative `[models.roots] instantiated_annotations` (separating DI-instantiated beans like Spring `@Service`/`@Component`/`@Repository` and Jakarta `@Singleton`/`@ApplicationScoped` from full-member `entry_annotations`, so dead `public` methods, overwide visibility, and write-only fields inside DI beans are now caught while keeping types, constructors, `@Override`, and framework-annotated members live), `[models.roots] expr_ref_attributes` (resolving SpEL `@bean.member(...)`, `#root.target.*`/`#this.*`, and `T(pkg.Type).*` references in `@PreAuthorize`/`@PostAuthorize`/`@Cacheable`/`@EventListener`/`@Value`/`@Scheduled`), and `[models.reflection] proxy_type_annotations` (protecting `public` methods on class-level `@Transactional`/`@Validated`/`@CacheConfig`/`@Secured` beans from `overwide-visibility`).
- Expanded Spring Boot, Spring Web, Spring Data, Spring JDBC (`JdbcClient`, `JdbcOperations`), JPA (`EntityManager`, `Query`), and Hibernate (`Session`, `Query`) presets with `blocking-in-async` models (keeping reactive repositories/clients clean), modern `org.springframework.ai.mcp.annotation.*` MCP annotations, Actuator/WebFlux/WebSocket/FailureAnalyzer/Scheduling/Caching supertypes, and Spring Security/Cache/Transaction AOP coverage.
- Declarative `[models.roots] member_ref_attributes` (e.g. `"io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker#fallbackMethod"`) so reflective member references stored in annotation attributes flow through the liveness graph (covering Resilience4j, Hystrix, MicroProfile Fault Tolerance, Spring `@Bean(initMethod/destroyMethod)` and `@Retryable(recover)`, MapStruct `@Mapping(qualifiedByName)`, JUnit `@MethodSource`/`@FieldSource`/`@EnabledIf`/`@DisabledIf`, and TestNG `@Test(dataProvider)`) (#24).
- New built-in `resilience4j` and `bukkit-paper` presets (34 presets total) plus expanded JDK/RxJava/Mutiny blocking calls, legacy wall clocks (`new Date()`, `new GregorianCalendar()`, `Calendar.getInstance()`, `Clock.system*()`, `Year`/`YearMonth`/`MonthDay.now()`, Joda constructors), Spring Data concrete repository supertypes, Spring 6 `@HttpExchange`, Quarkus Panache, and JAXB artifacts (#24, #26).
- Configurable `maxHeapSize` option on the Gradle `jakiri { }` extension and tasks (default `2g`).

### Changed

- Adopted the shared zero-dependency `io.pfaulabs:deslop-jvm-core:0.1.0` library for declarative JVM/Kotlin library model packs (42 built-in packs), `TomlReader`, JVM bytecode reference scanning, and external resource/GraphQL scanning, removing the duplicated implementations from `:semantic` and `:engine`.
- Extracted the whole-program analysis engine (`:engine`) out of `:cli`; `:cli` is now a thin argument-parsing entrypoint and `:jakiri-gradle-plugin` bundles `:engine`, `:semantic`, and `:engine-api` directly with zero dependency on `:cli`.

### Fixed

- Skip resolving `compileClasspath`/`testCompileClasspath` for empty source sets in `jakiri-model.init.gradle` and skip excluded modules cleanly via `-PjakiriExcluded` while preserving `usedByExcluded` (#39).
- Automatically treat project-declared `@Retention(RUNTIME)` annotations queried reflectively in live code (`isAnnotationPresent`, `getAnnotation`, `getDeclaredAnnotation`, `getAnnotationsByType`, `getDeclaredAnnotationsByType`) as reflective dispatch markers in `unwired-code` (#38).
- Fix `overwide-visibility` to record anonymous/local subclass overrides across both `main` and `test` source sets so `jakiri fix` never narrows test-overridden methods to `private` (#36), skip overridden interface `default`/base methods in `pass-through` (#28), and keep cross-module anonymous implementations exempt in `single-impl-abstraction` (#37).
- Fix `silent-exception` to treat Java 22+ unnamed catch variables (`_`) as ignored and render `_` cleanly (#32), never flag `catch (InterruptedException)` blocks that restore `Thread.currentThread().interrupt()` (#31), and recognize observable error-reporting calls on fields/parameters/collaborators before returning (#29).
- Fix `semantic-clone` to ignore processor-generated null checks (e.g. Lombok `@NonNull`) outside method body bounds (#27), preserve generic type arguments during canonicalization (#34), skip sibling overrides of the same inherited method and grandchild overrides restoring grandparent behavior (#33), skip version-shim modules with conflicting external artifact versions, and only suggest calling reachable/visible clone partners (#35).
- Stop classifying `Map.compute` and `Map.merge` as write-only collection mutations in `write-only-state`, since their remapping lambdas observe the previous stored value.
- Stop flagging encapsulated queries/delegates over `private` fields in `pass-through` when external callers cannot access the private field directly (#25).
- Scan single-segment class names on resource entrypoint keys (such as `main: demo.DemoPlugin` in `plugin.yml`/`paper-plugin.yml`) and stop suggesting telemetry annotations like Micrometer `@Timed` as `binding_annotations` in `unwired-code` diagnostics (#24, #26).
- Fix `blocking-in-async` subtype matching for exact-method and `*` specs (`BlockingQueue#take`, `Future#get`, `Socket#connect`, etc.), downstream scheduler tracking (`publishOn`, `observeOn`, `emitOn`), `Thread.ofVirtual().start(...)` / `Executors.newVirtualThreadPerTaskExecutor()` virtual thread detection, and `non_blocking_calls` for in-memory streams.
- Prevent `write-only-state` autofix from deleting statements inside unbraced `if`/`for`/`while` bodies, guard `MUTATE_COLLECTION` to actual mutable containers/atomics, and stop a single `@Value`/`@ConfigProperty` field from treating an entire `@Service` class as a config class.
- Fix `SymbolKeys` annotation alignment on `TYPE_USE`/`@Repeatable` annotations and `TypeVariable`/`IntersectionType` subtype checks, `record` component duplicate declarations, `MethodBodyAnalyzer` false `fake-implementation` hits on identifiers like `getTodos()`, `DirectiveScanner` parens inside annotation strings, `GraphqlSchemaScanner` bodyless declarations, and line-free fingerprints in `blocking-in-async`, `time-in-test`, `silent-exception`, and `exception-cause-erasure`.
- Fix Gradle plugin worker environment scrubbing (`setEnvironment`), stale `URLClassLoader` caching and JAR pruning in `JakiriWork`/`BundledRuntimeSource`, relative `--baseline`/`--write-baseline`/`--output` path resolution, Windows `/classes/java/` separator handling in `GradleModelLoader`, and project model filename collisions in `jakiri-model.init.gradle`.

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

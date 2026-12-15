# time-in-test

**Profile:** slop · **Severity:** warning · **Category:** Tests · **Precision:** 0.96 (44 TP / 2 FP, 95% CI [0.85, 0.99] across 5 corpus repos)

Real wall-clock time or `Thread.sleep` used directly in a test.

Tests that call `Thread.sleep`, `TimeUnit.sleep`, `LockSupport.parkNanos`, `Instant.now()`, `LocalDateTime.now()`, or `System.currentTimeMillis()` directly become slow or flaky under CI load and across midnight/DST boundaries.

```text
warning[time-in-test]: test calls `java.lang.Thread.sleep`, tying test outcome to real wall-clock time
 --> src/test/java/com/example/WorkerTest.java:12:9
  |
12 |         Thread.sleep(200);
   |         ^^^^^^^^^^^^^^^^^
  = evidence: direct call to `java.lang.Thread.sleep` inside test code
  = fix: wait on a deterministic latch, `CompletableFuture`, or polling assertion instead of sleeping
  = legit if: test deliberately verifies real timeout/sleep behavior — suppress with `// jakiri-ignore[time-in-test]: <reason>`
```

## When it stays silent

- Production source sets (only test source sets and `@Test` methods are checked) and slow/integration/benchmark suites.
- Test methods that accept a `java.time.Clock` parameter, or `Instant.now(clock)` calls with an explicit `Clock`.
- Wall-clock reads (`Instant.now()`, `ZonedDateTime.now()`, `System.currentTimeMillis()`) outside test assertions, or passed merely as input data to the system under test rather than compared in an assertion.
- Zero-duration sleeps (`Thread.sleep(0)`), sleeps inside polling loops (`while`/`do-while`/`for` with early exit), lambda/anonymous worker callbacks, `@Override` stub methods, `@Timeout`-annotated tests, and `@Test` methods with no assertions.
- Generated code.

## When the finding is wrong

```java
// jakiri-ignore[time-in-test]: verifies actual wall-clock expiry of OS timer
Thread.sleep(50);
```

Use `// jakiri-ignore-file[time-in-test]: <reason>` to suppress the rule for an entire file.

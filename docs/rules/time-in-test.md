# time-in-test

**Profile:** slop · **Severity:** warning · **Category:** Tests · **Precision:** 0.96 (44/46, 95% CI [0.85, 0.99])

Tests that sleep on real time (`Thread.sleep`, `TimeUnit.sleep`, `LockSupport.parkNanos`/`parkUntil`) or assert against uninjected wall-clock reads (`Instant.now()`, `LocalDateTime.now()`, `System.currentTimeMillis()`).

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

## Fix

Replace sleeps with a deterministic latch, `CompletableFuture`, or polling assertion; inject a fixed `java.time.Clock` (`Clock.fixed(...)`) instead of reading the system clock.

## When it stays silent

- Production source sets, generated code, and slow suites (`integration`, `functional`, `e2e`, `acceptance`, `perf`, `benchmark`, `load`, `stress`, `soak`, `smoke`, and Maven Failsafe `IT*` / `*IT` / `*ITCase` integration tests).
- Tests accepting a `java.time.Clock` parameter, or calls passing an explicit `Clock` (`Instant.now(clock)`).
- Wall-clock reads outside assertions (e.g. creating test fixtures or logging).
- Zero-duration sleeps (`Thread.sleep(0)`), sleeps inside polling loops (`while`/`do-while`/`for` with early exit), worker/callback lambdas, `@Override` methods, `@Timeout` tests, and tests without assertions.

## Suppression

```java
// jakiri-ignore[time-in-test]: verifies actual wall-clock expiry of OS timer
Thread.sleep(50);
```

Also supports `// jakiri-ignore-file[time-in-test]: <reason>` and `@SuppressWarnings("jakiri:time-in-test")` with an adjacent `// <reason>` comment.

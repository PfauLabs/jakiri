# blocked-event-loop

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A handler that returns a `Mono`, `Flux`, `Uni` or `Multi` and waits on the way there: for a JDBC query, a `RestTemplate`, `Thread.sleep` or `block()`. A reactive server has about as many threads as the machine has cores. A few slow queries at the same time, and the whole server stands still.

[`blocking-in-async`](blocking-in-async.md) finds such a call right inside of an operator. This rule follows the calls through other methods.

```text
warning[blocked-event-loop]: `JdbcTemplate.queryForObject` blocks the event loop, and other requests have to wait
 --> src/main/java/com/example/Names.java:21:16
   = evidence: `Names.name` calls `Mono.map` (src/main/java/com/example/Names.java:17:16)
   = evidence: `Names.load` calls `JdbcTemplate.queryForObject` (src/main/java/com/example/Names.java:21:16)
   = evidence: `Names.name` runs on a thread of the event loop, and there are only about as many as the machine has cores
   = fix: use a reactive client, or `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`
   = legit if: it never takes more than a moment — suppress with `// jakiri-ignore[blocked-event-loop]: <reason>`
```

## Fix

```java
return Mono.fromCallable(() -> load(id)).subscribeOn(Schedulers.boundedElastic());
```

## When it stays silent

- The application runs on Spring MVC, where each request has a thread of its own.
- A method on the way moves the work to other threads (`subscribeOn`, `publishOn`).
- The handler has `@Blocking` or `@RunOnVirtualThread`.

## Suppression

```java
// jakiri-ignore[blocked-event-loop]: reads a value that is always in memory
return jdbc.queryForObject(SQL, String.class, id);
```

Also supports `// jakiri-ignore-file[blocked-event-loop]: <reason>` and `@SuppressWarnings("jakiri:blocked-event-loop")` with an adjacent `// <reason>` comment.

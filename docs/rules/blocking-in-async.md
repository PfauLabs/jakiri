# blocking-in-async

**Profile:** experimental · **Severity:** error · **Category:** Async safety

Synchronous blocking calls (`Thread.sleep`, `TimeUnit.sleep`, `Files.*`, blocking `InputStream`/`OutputStream`/`Reader`/`Writer`, JDBC `Statement.execute*`, `HttpClient.send`, `Future.get`, `CompletableFuture.join`/`get`, `CountDownLatch.await`) inside Reactor, RxJava, Mutiny, Netty, Vert.x, or default-`commonPool` `CompletableFuture` stages.

```text
error[blocking-in-async]: blocking call `java.lang.Thread.sleep` inside reactor context
 --> src/main/java/com/example/Feed.java:14:13
  |
14 |             Thread.sleep(50);
   |             ^^^^^^^^^^^^^^^^
  = evidence: `java.lang.Thread.sleep` blocks the calling thread inside a non-blocking reactor stage
  = evidence: not offloaded to a blocking scheduler (`Schedulers.boundedElastic()` / `Schedulers.io()`) or virtual thread
  = fix: replace with a non-blocking API or offload onto a blocking scheduler / virtual-thread executor
  = legit if: the enclosing pipeline is guaranteed to run on a dedicated blocking pool — suppress with `// jakiri-ignore[blocking-in-async]: <reason>`
```

## Fix

Replace with a non-blocking API, or offload onto a blocking scheduler (`Schedulers.boundedElastic()`, `Schedulers.io()`, `executeBlocking`) or a virtual-thread executor.

## When it stays silent

- Java 21+ Virtual Threads (`Executors.newVirtualThreadPerTaskExecutor()`, `Thread.startVirtualThread(...)`, `Thread.ofVirtual()`).
- Pipelines offloaded to `Schedulers.boundedElastic()`, `Schedulers.io()`, `Infrastructure.getDefaultWorkerPool()`, or Vert.x `executeBlocking`.
- `CompletableFuture.supplyAsync`/`thenApplyAsync` with an explicit `Executor`, and `.join()` inside `CompletableFuture.allOf(...).thenApply(...)`.
- Test code and generated code.

## Suppression

```java
// jakiri-ignore[blocking-in-async]: caller always subscribes on a dedicated blocking executor
return Mono.fromCallable(() -> Files.readString(path));
```

Also supports `// jakiri-ignore-file[blocking-in-async]: <reason>` and `@SuppressWarnings("jakiri:blocking-in-async")` with an adjacent `// <reason>` comment.

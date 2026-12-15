# blocking-in-async

**Profile:** experimental · **Severity:** error · **Category:** Async safety

Blocking I/O or sleep called synchronously inside a non-blocking async context.

Flags `Thread.sleep`, `TimeUnit.sleep`, `Files.*`, blocking `InputStream`/`OutputStream`/`Reader`/`Writer`, JDBC `Statement.execute*`, `HttpClient.send`, `Future.get`, `CompletableFuture.join`/`get`, and `CountDownLatch.await` when invoked synchronously inside Reactor (`Mono`/`Flux`), RxJava, Mutiny, Netty event-loop handlers, Vert.x handlers, or default-`commonPool` `CompletableFuture` stages.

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

## When it stays silent

- Code running inside Java 21+ Virtual Threads (`Executors.newVirtualThreadPerTaskExecutor()`, `Thread.startVirtualThread(...)`, `Thread.ofVirtual()`).
- Reactive chains offloaded to `Schedulers.boundedElastic()`, `Schedulers.io()`, `Infrastructure.getDefaultWorkerPool()`, or Vert.x `executeBlocking`.
- `CompletableFuture.supplyAsync`/`thenApplyAsync` passed an explicit `Executor`.
- Test code and generated code.

## When the finding is wrong

```java
// jakiri-ignore[blocking-in-async]: caller always subscribes on a dedicated blocking executor
return Mono.fromCallable(() -> Files.readString(path));
```

Use `// jakiri-ignore-file[blocking-in-async]: <reason>` to suppress the rule for an entire file.

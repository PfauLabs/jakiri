# silent-exception

**Profile:** experimental · **Severity:** error · **Category:** Error discipline

Production `catch` block that silently drops an exception: bare empty block, `printStackTrace()`/`System.out`/`System.err`, message-only log without the throwable object, unlogged fallback return (`null`/`List.of()`/`false`), or `InterruptedException` without restoring interrupt status.

```text
error[silent-exception]: empty `catch (java.io.IOException e)` silently swallows the failure
 --> src/main/java/com/example/Store.java:19:11
  |
19 |         } catch (IOException e) {
   |           ^^^^^^^^^^^^^^^^^^^^^^^
  = evidence: catch block has no statements and does not propagate or handle `java.io.IOException`
  = fix: propagate the exception, wrap it in a domain error, or handle the failure explicitly
  = legit if: failure is genuinely benign (e.g. best-effort cleanup) — rename the variable to `ignored` or suppress with `// jakiri-ignore[silent-exception]: <reason>`
```

## Fix

Propagate or wrap the exception, log it with the throwable (`log.warn("...", e)`), or restore `Thread.currentThread().interrupt()` for `InterruptedException`. For genuinely benign failures, rename the catch variable to `ignored` or add an intent comment.

## When it stays silent

- An `InterruptedException` in a loop that a flag stops (`while (isActive)`), if each round asks the flag, and the class sets it to the value that ends the loop before it interrupts the thread or calls `shutdownNow()`. An interrupt that such a loop restored would end each pause that follows.
- An `InterruptedException` that ends the thread: the `catch` is in a lambda that goes straight into `new Thread(...)`, `Thread.startVirtualThread(...)` or the `start` of a `Thread.Builder`, it hands the failure on (`future.completeExceptionally(e)`) or logs the exception, and nothing after it waits or asks for the interrupt.
- A `catch` of Kafka's `WakeupException` alone that calls `wakeup()` on the same consumer again on every path, so that the next poll throws it. If the `try` uses several consumers, each one has to be woken.
- A method of the caught exception itself hands its message on, as in `e.printError(environment)`.
- Catch parameters named `ignored`, `ignore`, or `_` (except `InterruptedException`, which must still rethrow or restore interrupt status).
- Empty catch blocks with an explanatory comment (without `TODO`/`FIXME`).
- Structured logging that passes the throwable (`log.warn("...", e)`), and fallback returns accompanied by logging or an error handler.
- Uninterruptible loops that record an `interrupted` flag and restore `Thread.currentThread().interrupt()` later in the same method.
- Cleanup/boundary contexts (`close`, `shutdown`, `delete`, `release`, `finally`, `@PreDestroy`, `@Scheduled`, `@EventListener`), `clone()` catching `CloneNotSupportedException`, `try*` methods returning a fallback on a specific exception, and parse/probe helpers catching benign format or existence exceptions.
- Test code and generated code.

## Suppression

```java
// jakiri-ignore[silent-exception]: CLI entry point prints fatal error directly to stderr
} catch (RuntimeException e) {
    System.err.println(e.getMessage());
}
```

Also supports `// jakiri-ignore-file[silent-exception]: <reason>` and `@SuppressWarnings("jakiri:silent-exception")` with an adjacent `// <reason>` comment.

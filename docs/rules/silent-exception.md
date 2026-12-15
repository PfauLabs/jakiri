# silent-exception

**Profile:** experimental · **Severity:** error · **Category:** Error discipline

Caught exception silently dropped, printed to stdout/stderr, logged without the throwable, or `InterruptedException` without restoring interrupt status.

Java's checked exceptions frequently cause coding agents to insert defensive `catch` blocks that hide real failures behind bare empty blocks, `e.printStackTrace()`, message-only logs (`log.error(e.getMessage())`) that drop the stack trace, unlogged `return null`/`List.of()` fallbacks, or `catch (InterruptedException e)` without calling `Thread.currentThread().interrupt()`.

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

## When it stays silent

- Catch blocks whose exception parameter is named `ignored`, `ignore`, or `_` (except `InterruptedException`, where interrupt status must still be restored or rethrown).
- Empty catch blocks containing an explanatory comment (unless it contains a `TODO`/`FIXME` marker).
- Structured best-effort logging (`log.warn("...", e)`) that passes the throwable object to the logger, as well as logged or observer-handled fallback returns.
- Uninterruptible-loop `InterruptedException` catches that record an `interrupted` flag and restore `Thread.currentThread().interrupt()` later in the same method (e.g. in `finally`).
- Cleanup/boundary contexts (`close`, `shutdown`, `delete`, `release`, `finally`, `@PreDestroy`, `@Scheduled`, `@EventListener`), `clone()` catching `CloneNotSupportedException`, `try*` methods catching a specific non-generic exception to return a fallback, and parse/probe helpers catching benign format or existence exceptions.
- Test code and generated code.

## When the finding is wrong

```java
// jakiri-ignore[silent-exception]: top-level scheduler loop must keep running after logging
} catch (RuntimeException e) {
    log.error("Tick failed", e);
}
```

Use `// jakiri-ignore-file[silent-exception]: <reason>` to suppress the rule for an entire file.

# lost-thread-context

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A task for another thread that asks for something only the thread of the request has: the logged-in user from `SecurityContextHolder`, the current request, or a `ThreadLocal` that the request has set. In the other thread it is empty, or worse, it still has the data of an earlier request.

```text
warning[lost-thread-context]: this runs in another thread, where `SecurityContextHolder.getContext` does not have the data of the request
 --> src/main/java/com/example/Audit.java:16:9
   = evidence: `ExecutorService.submit` runs the task in another thread (src/main/java/com/example/Audit.java:16:9)
   = evidence: `Audit.log` calls `Audit.user` (src/main/java/com/example/Audit.java:16:54)
   = evidence: `Audit.user` calls `SecurityContextHolder.getContext` (src/main/java/com/example/Audit.java:12:16)
   = fix: read the value before the hand-over and pass it to the task
   = legit if: something carries the context over — suppress with `// jakiri-ignore[lost-thread-context]: <reason>`
```

## Fix

```java
var user = user();
pool.submit(() -> log(text, user));
```

## When it stays silent

- The task sets the value itself first.
- The read is a fallback for a parameter that is null (`if (user == null)`), and the task passes a new object.
- The `ThreadLocal` has an initial value, so each thread has its own.
- The program uses something that carries the context over, such as `DelegatingSecurityContextExecutor` or a `TaskDecorator`.

## Suppression

```java
// jakiri-ignore[lost-thread-context]: the pool copies the context
pool.submit(() -> log(user()));
```

Also supports `// jakiri-ignore-file[lost-thread-context]: <reason>` and `@SuppressWarnings("jakiri:lost-thread-context")` with an adjacent `// <reason>` comment.

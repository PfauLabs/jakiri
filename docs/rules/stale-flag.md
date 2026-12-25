# stale-flag

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A thread that loops until a plain field changes. Without `volatile` or a lock the compiler may read the field only once, and the loop never ends. It tends to work on the developer's machine and to hang on the server, where the code runs long enough to be compiled.

```text
warning[stale-flag]: this loop may never see that `isRunning` has changed
 --> src/main/java/com/example/Worker.java:17:16
   = evidence: `Worker.stop` changes it in another thread (src/main/java/com/example/Worker.java:42:9)
   = evidence: `isRunning` is not `volatile`, so the compiled loop may read it only once
   = fix: make `isRunning` `volatile`
   = legit if: the loop and the change run in the same thread — suppress with `// jakiri-ignore[stale-flag]: <reason>`
```

## Fix

```java
private volatile boolean isRunning = true;
```

**Autofix:** `jakiri fix` makes the field `volatile`.

## When it stays silent

- The loop itself changes the field, or takes a lock on each round.
- The loop is not in a `run()` method or a function literal, so that there is no sign of a second thread.

## Suppression

```java
// jakiri-ignore[stale-flag]: stop() is called from step()
while (isRunning) {
```

Also supports `// jakiri-ignore-file[stale-flag]: <reason>` and `@SuppressWarnings("jakiri:stale-flag")` with an adjacent `// <reason>` comment.

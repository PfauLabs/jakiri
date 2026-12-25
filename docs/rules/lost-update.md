# lost-update

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A value that is read from a `ConcurrentHashMap` or an `AtomicInteger`, changed, and written back in a second step. What another thread writes in between is lost. The thread-safe type hides the mistake, since each step on its own is safe.

```text
warning[lost-update]: this overwrites what another thread has put into `counts` since the value was read
 --> src/main/java/com/example/Words.java:19:9
   = evidence: the new value comes from the one read before (src/main/java/com/example/Words.java:18:19)
   = evidence: `counts` is thread-safe, but only within one call
   = fix: use `compute` or `merge`
   = legit if: only one thread writes — suppress with `// jakiri-ignore[lost-update]: <reason>`
```

## Fix

```java
counts.merge(word, 1, Integer::sum);
```

**Autofix:** `jakiri fix` turns `counts.put(word, counts.getOrDefault(word, 0) + n)` into `merge`, and `total.set(total.get() + n)` into `addAndGet`. Other shapes stay as they are.

## When it stays silent

- The new value does not depend on the old one, as when a cache is filled.
- The method holds a lock.
- The code changes an `Atomic…` variable nowhere with `incrementAndGet`, `compareAndSet` or the like. Then a single thread may be all that writes it.

## Suppression

```java
// jakiri-ignore[lost-update]: only the reader thread calls this
counts.put(word, old + 1);
```

Also supports `// jakiri-ignore-file[lost-update]: <reason>` and `@SuppressWarnings("jakiri:lost-update")` with an adjacent `// <reason>` comment.

# inconsistent-lock

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A field that the code changes under a lock, except in one place. A change made there without the lock can get lost, or other threads see it late.

jakiri works out from the code which lock belongs to a field, so it needs no `@GuardedBy`. A private method whose callers all hold the lock counts as guarded.

```text
warning[inconsistent-lock]: `scheduledTask` is changed here without the lock that the other code holds for it
 --> src/main/java/com/example/Cleaner.java:148:9
   = evidence: 3 other reads and writes hold `this`, such as in `Cleaner.stop` (src/main/java/com/example/Cleaner.java:82:13)
   = evidence: `Cleaner.run` calls `Cleaner.scheduleNext` without it (src/main/java/com/example/Cleaner.java:106:9)
   = fix: take `this` here as well, or make the field `volatile` if each access stands alone
   = legit if: only one thread can get here — suppress with `// jakiri-ignore[inconsistent-lock]: <reason>`
```

## Fix

```java
private synchronized void scheduleNext(Duration delay) {
    scheduledTask = executor.schedule(this::run, delay.toMillis(), TimeUnit.MILLISECONDS);
}
```

## When it stays silent

- The place without the lock only reads the field.
- The field is `final` or `volatile`, or only constructors get to the change.
- Fewer than three accesses hold the lock, or fewer than twice as many as do not.
- Only one method takes the lock, so it may be there for something else.

## Suppression

```java
// jakiri-ignore[inconsistent-lock]: runs before the threads start
balance = 0;
```

Also supports `// jakiri-ignore-file[inconsistent-lock]: <reason>` and `@SuppressWarnings("jakiri:inconsistent-lock")` with an adjacent `// <reason>` comment.

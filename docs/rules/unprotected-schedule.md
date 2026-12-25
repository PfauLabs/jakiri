# unprotected-schedule

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A periodic task that lets an exception out. `ScheduledExecutorService` never runs such a task again and says nothing about it, and a `Timer` stops with all its tasks. One lost connection, and the clean-up or the sync does not happen until the next restart.

jakiri follows the calls of the task through the whole program and reports it only if the exception comes from outside of it: a database, the network, a file.

```text
warning[unprotected-schedule]: one `DataAccessException` stops this periodic task for good
 --> src/main/java/com/example/Checkpoints.java:42:9
   = evidence: `scheduleAtFixedRate` never runs a task again once it has thrown, and says nothing
   = evidence: `Checkpoints.start` calls `CheckpointStore.cleanExpired` (src/main/java/com/example/Checkpoints.java:43:23)
   = evidence: `CheckpointStore.cleanExpired` calls `JdbcTemplate.update`, which throws `DataAccessException` (src/main/java/com/example/CheckpointStore.java:88:23)
   = fix: catch and log exceptions inside the task, so that the next run still happens
   = legit if: the task is meant to stop at its first failure — suppress with `// jakiri-ignore[unprotected-schedule]: <reason>`
```

## Fix

```java
scheduler.scheduleAtFixedRate(() -> {
    try {
        store.cleanExpired(maxAge);
    } catch (RuntimeException e) {
        log.error("Could not clean up the checkpoints, trying again later", e);
    }
}, 1, 1, TimeUnit.HOURS);
```

## When it stays silent

- The task catches the exception, or everything that can throw it does.
- The exception tells of a mistake in the code, such as `IllegalArgumentException`, or is not declared by the library that throws it.
- The exception is called after an end, such as `ShutdownException`, or comes from more than six calls away.
- Another scheduler runs the task. Those of Spring, Quartz and Vert.x go on after a failure.
- A call may run one of more than four implementations, so that there is no telling which one it is.

## Suppression

```java
// jakiri-ignore[unprotected-schedule]: a second attempt would send the mails twice
scheduler.scheduleAtFixedRate(this::sendMails, 0, 1, TimeUnit.DAYS);
```

Also supports `// jakiri-ignore-file[unprotected-schedule]: <reason>` and `@SuppressWarnings("jakiri:unprotected-schedule")` with an adjacent `// <reason>` comment.

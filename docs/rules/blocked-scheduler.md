# blocked-scheduler

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A `@Scheduled` method that waits for another server, in an application with more than one of them. Spring runs all of them on a single thread unless you tell it to use more. If the other server hangs, the mails, the cleanup and everything else on a schedule stand still, and nothing in the log says so.

```text
warning[blocked-scheduler]: while `Rates.load` waits for another server, no other scheduled method runs
 --> src/main/java/com/example/Rates.java:21:9
   = evidence: `Rates.load` calls `RestTemplate.getForObject` (src/main/java/com/example/Rates.java:21:9)
   = evidence: Spring runs all `@Scheduled` methods on one thread, unless a setting says otherwise
   = evidence: `Mails.send` (src/main/java/com/example/Mails.java:15:5) and 2 more have to wait
   = fix: set `spring.task.scheduling.pool.size` to the number of these methods, or turn on virtual threads
   = legit if: the other methods can wait — suppress with `// jakiri-ignore[blocked-scheduler]: <reason>`
```

## Fix

```yaml
spring:
  task:
    scheduling:
      pool:
        size: 4
```

## When it stays silent

- The application has only one `@Scheduled` method.
- `spring.task.scheduling.pool.size` or `spring.threads.virtual.enabled` is set, or the application has a `TaskScheduler` of its own.
- The method also has `@Async`, so that another thread runs it.

## Suppression

```java
// jakiri-ignore[blocked-scheduler]: the other one only runs at night
client.getForObject(url, Rates.class);
```

Also supports `// jakiri-ignore-file[blocked-scheduler]: <reason>` and `@SuppressWarnings("jakiri:blocked-scheduler")` with an adjacent `// <reason>` comment.

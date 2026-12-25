# leftover-thread-local

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A `ThreadLocal` that gets a value and never loses it. A server uses the same threads for one request after the other, so the next request on the thread finds the user, the tenant or the language of the one before.

```text
warning[leftover-thread-local]: `USER` is never cleared, so the next request on this thread sees the value of this one
 --> src/main/java/com/example/LoginFilter.java:19:9
   = evidence: `LoginFilter.doFilter` sets it, and nothing in the program calls `remove()`
   = evidence: a server uses its threads again for the requests of other people
   = fix: call `USER.remove()` in a `finally` when the request ends
   = legit if: each thread only ever serves one task — suppress with `// jakiri-ignore[leftover-thread-local]: <reason>`
```

## Fix

```java
USER.set(user);
try {
    chain.doFilter(request, response);
} finally {
    USER.remove();
}
```

## When it stays silent

- Something in the program calls `remove()`, sets a constant such as `null`, or puts back the value from before.
- Each thread makes an object for itself and keeps it on purpose, as with a `SimpleDateFormat`.

## Suppression

```java
// jakiri-ignore[leftover-thread-local]: the program ends after one task
USER.set(user);
```

Also supports `// jakiri-ignore-file[leftover-thread-local]: <reason>` and `@SuppressWarnings("jakiri:leftover-thread-local")` with an adjacent `// <reason>` comment.

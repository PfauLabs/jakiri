# logged-secret

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A password or an API key that becomes a part of a log message. Logs are kept for long, get copied to other systems, and many people can read them.

```text
warning[logged-secret]: this writes `password` to the log
 --> src/main/java/com/example/Login.java:11:9
   = evidence: logs are kept for long, and many people and tools can read them
   = fix: leave the value out, or log only whether there is one
   = legit if: the value is no secret in spite of its name — suppress with `// jakiri-ignore[logged-secret]: <reason>`
```

## Fix

```java
log.info("login of {}", login.name());
```

## When it stays silent

- The message only gets something about the secret, such as its length.
- The name only talks about a secret, as in `hasPassword`.

## Suppression

```java
// jakiri-ignore[logged-secret]: the password of the demo account
log.info("demo password: {}", demoPassword);
```

Also supports `// jakiri-ignore-file[logged-secret]: <reason>` and `@SuppressWarnings("jakiri:logged-secret")` with an adjacent `// <reason>` comment.

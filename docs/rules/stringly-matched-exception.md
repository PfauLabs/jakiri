# stringly-matched-exception

**Profile:** experimental · **Severity:** warning · **Category:** Error discipline

Production `catch` branch matching `getMessage()`, `getLocalizedMessage()`, or `toString()` against a string literal (`contains`, `startsWith`, `endsWith`, `equals`, `equalsIgnoreCase`, `matches`, `indexOf`, `lastIndexOf`) when a reachable project `throw` (up to 6 call hops across modules) produces a matching literal message.

```text
warning[stringly-matched-exception]: distinguishes exceptions from `com.example.SessionClient.open` by matching message text `"rate limited"` with `contains`
 --> src/main/java/com/example/Handler.java:9:42
  |
 9 |         if (e.getMessage() != null && e.getMessage().contains("rate limited")) {
  |                                       ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
  = evidence: matches thrown message at src/main/java/com/example/SessionClient.java:6:9
  = evidence: exception messages are prose for humans: rewording the message silently breaks this catch branch
  = fix: throw a dedicated exception subclass (or expose an enum/code field) from `com.example.SessionClient.open` and match on type or code instead of message text
  = legit if: the exception text originates outside this project and exposes no type or code — suppress with `// jakiri-ignore[stringly-matched-exception]: <reason>`
```

## Fix

Throw a dedicated exception subclass (or expose a structured error code enum/field) at the origin and match on type or code instead of message text.

## When it stays silent

- Message text originating solely from external libraries, the JDK, or databases (no matching project `throw` in the call graph).
- `instanceof` checks or switches on structured error codes.
- Logging `e.getMessage()` without branching on its contents.
- Test files.

## Suppression

```java
// jakiri-ignore[stringly-matched-exception]: legacy wire protocol text from external daemon
if (e.getMessage().contains("rate limited")) { ... }
```

Also supports `// jakiri-ignore-file[stringly-matched-exception]: <reason>` and `@SuppressWarnings("jakiri:stringly-matched-exception")` with an adjacent `// <reason>` comment.

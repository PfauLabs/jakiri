# stringly-matched-exception

**Profile:** experimental · **Severity:** warning · **Category:** Error discipline

Catch branch distinguishing project exceptions by matching `getMessage()` text instead of types or codes.

Flags production `catch` branches that inspect the caught exception's message (`getMessage()`, `getLocalizedMessage()`, or `toString()`) using `contains`, `startsWith`, `endsWith`, `equals`, `equalsIgnoreCase`, `matches`, `indexOf`, or `lastIndexOf` against a string literal when `jakiri` can trace a reachable project `throw` inside the `try` block or its call graph (up to 6 hops across files and modules) whose literal message matches that text.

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

## When it stays silent

- Matching message text that only originates from external libraries, the JDK, or databases (no matching project `throw` in the call graph).
- Checking `instanceof` on a dedicated exception type or switching on a structured error code enum/field.
- Passing `e.getMessage()` to a logger without branching on its contents.
- Asserting exception messages in test files.

## When the finding is wrong

```java
// jakiri-ignore[stringly-matched-exception]: legacy wire protocol text from external daemon
if (e.getMessage().contains("rate limited")) { ... }
```

Use `// jakiri-ignore-file[stringly-matched-exception]: <reason>` to suppress the rule for an entire file.

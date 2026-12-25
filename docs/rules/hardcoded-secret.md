# hardcoded-secret

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A password or a key that is written into the code. Everyone with access to the repository or the jar has it, and removing it from the code does not remove it from the history of Git.

```text
warning[hardcoded-secret]: this secret is written into the code
 --> src/main/java/com/example/Tokens.java:8:41
   = evidence: `JWT_SECRET` gets its value here
   = evidence: everyone who gets the source or the jar has it, and it stays in the history of Git
   = fix: read it from the environment or a secret store, and replace the one that is known now
   = legit if: it protects nothing, as in a demo — suppress with `// jakiri-ignore[hardcoded-secret]: <reason>`
```

## Fix

```java
private static final String JWT_SECRET = System.getenv("JWT_SECRET");
```

## When it stays silent

- The text looks like a name, a placeholder, an address or a message.
- The text is a hash that BCrypt has made, or a salt.
- The code is a test.

## Suppression

```java
// jakiri-ignore[hardcoded-secret]: the key of the public demo
private static final String API_KEY = "demo-4711-key";
```

Also supports `// jakiri-ignore-file[hardcoded-secret]: <reason>` and `@SuppressWarnings("jakiri:hardcoded-secret")` with an adjacent `// <reason>` comment.

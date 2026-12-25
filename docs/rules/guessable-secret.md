# guessable-secret

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A token, a password or a confirmation code made with `Random` or `Math.random()`. Their next values follow from the ones before. Someone who asks for a few codes can work out the next one, which goes to somebody else.

```text
warning[guessable-secret]: `resetToken` can be guessed, since `Random.nextLong` is predictable
 --> src/main/java/com/example/Accounts.java:10:34
   = evidence: someone who has seen a few values can work out the next ones
   = fix: use `java.security.SecureRandom`
   = legit if: nothing is protected by the value — suppress with `// jakiri-ignore[guessable-secret]: <reason>`
```

## Fix

```java
private static final SecureRandom RANDOM = new SecureRandom();
```

**Autofix:** `jakiri fix` turns `new Random()` into `new SecureRandom()` if the method makes it itself.

## When it stays silent

- The variable or method does not have the name of a secret.
- The `Random` is a `SecureRandom`.

## Suppression

```java
// jakiri-ignore[guessable-secret]: only for the test data
var token = Long.toHexString(random.nextLong());
```

Also supports `// jakiri-ignore-file[guessable-secret]: <reason>` and `@SuppressWarnings("jakiri:guessable-secret")` with an adjacent `// <reason>` comment.

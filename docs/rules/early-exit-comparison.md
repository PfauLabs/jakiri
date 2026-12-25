# early-exit-comparison

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A key or signature that the program compares with `equals`. It stops at the first character that is different, so the time of the answer tells an attacker how much of a guess is right.

```text
warning[early-exit-comparison]: the time that this comparison takes tells an attacker how much of a guess is right
 --> src/main/java/com/example/Hooks.java:27:13
   = evidence: `Hooks.sign` makes the right signature
   = evidence: `String.equals` stops at the first character that is different
   = fix: compare the bytes with `MessageDigest.isEqual`, which always takes the same time
   = legit if: nobody outside can send requests — suppress with `// jakiri-ignore[early-exit-comparison]: <reason>`
```

## Fix

```java
if (!MessageDigest.isEqual(sign(body).getBytes(UTF_8), signature.getBytes(UTF_8))) {
    throw new IllegalArgumentException("wrong signature");
}
```

## When it stays silent

- No request leads to the comparison.
- The other side is a constant or a field, as in `apiKey.equals("")`.

## Suppression

```java
// jakiri-ignore[early-exit-comparison]: only the admin network reaches this port
if (apiKey.equals(key)) {
```

Also supports `// jakiri-ignore-file[early-exit-comparison]: <reason>` and `@SuppressWarnings("jakiri:early-exit-comparison")` with an adjacent `// <reason>` comment.

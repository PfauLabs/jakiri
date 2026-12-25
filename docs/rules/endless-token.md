# endless-token

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A signed token (JWT) without a time at which it ends. A token that leaks, for example in a log or on a lost phone, works forever.

```text
warning[endless-token]: this token never expires, so whoever gets hold of one is logged in forever
 --> src/main/java/com/example/Tokens.java:14:16
   = evidence: `Tokens.create` signs it without a time at which it ends
   = evidence: nothing in `Tokens` lets tokens expire in another way
   = fix: set the end with `expiration`, and give out a new token from time to time
   = legit if: tokens can be revoked somewhere else — suppress with `// jakiri-ignore[endless-token]: <reason>`
```

## Fix

```java
return Jwts.builder()
        .subject(user)
        .expiration(Date.from(Instant.now().plus(Duration.ofHours(1))))
        .signWith(key)
        .compact();
```

## When it stays silent

- The token gets a map of claims, which may have the end in it.
- Anything in the class has to do with an end, as when the tokens are in Redis with a time to live.

## Suppression

```java
// jakiri-ignore[endless-token]: the table of sessions decides who is logged in
return Jwts.builder().subject(user).signWith(key).compact();
```

Also supports `// jakiri-ignore-file[endless-token]: <reason>` and `@SuppressWarnings("jakiri:endless-token")` with an adjacent `// <reason>` comment.

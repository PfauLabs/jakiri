# unverified-token

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A JWT from a request that is only decoded. Its content is plain text that anyone can write. Only the signature shows that the token comes from your server.

```text
warning[unverified-token]: nothing checks the signature of this token, so anyone can write one
 --> src/main/java/com/example/Tokens.java:14:16
   = evidence: `JWT.decode` only reads the content
   = evidence: neither `Tokens.user` nor what calls it verifies the token, which comes from the request
   = fix: verify the token with the key of the issuer before you read it
   = legit if: a gateway in front of this server has checked it — suppress with `// jakiri-ignore[unverified-token]: <reason>`
```

## Fix

```java
JWT.require(Algorithm.HMAC256(key)).build().verify(token).getSubject()
```

## When it stays silent

- The method, one that it calls or one that leads to it verifies the token.
- Nothing shows that the token comes from a request.

## Suppression

```java
// jakiri-ignore[unverified-token]: the gateway checks it
JWT.decode(token).getSubject();
```

Also supports `// jakiri-ignore-file[unverified-token]: <reason>` and `@SuppressWarnings("jakiri:unverified-token")` with an adjacent `// <reason>` comment.

# weak-password-hash

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A password that goes through MD5, SHA-1 or SHA-256 before it is stored or compared. These are made to be fast. If the table of users ever leaks, a graphics card finds most of the passwords within hours, with or without a salt.

```text
warning[weak-password-hash]: this hash does not protect passwords
 --> src/main/java/com/example/Users.java:42:30
   = evidence: `password` goes through `Md5Util.md5`
   = evidence: a graphics card tries billions of passwords per second against a hash like that
   = evidence: 3 more calls do the same, the next one (src/main/java/com/example/Users.java:61:30)
   = fix: use `BCryptPasswordEncoder` or Argon2, which are slow on purpose
   = legit if: another system asks for this format — suppress with `// jakiri-ignore[weak-password-hash]: <reason>`
```

## Fix

```java
var encoder = new BCryptPasswordEncoder();
user.setPassword(encoder.encode(password));
```

## When it stays silent

- The method also uses a `PasswordEncoder` or BCrypt, as one that gives old users a new hash.
- The password is one of several parts of the text, as in the signature of a cookie.

## Suppression

```java
// jakiri-ignore[weak-password-hash]: the old ERP compares MD5
user.setPassword(Md5Util.md5(password));
```

Also supports `// jakiri-ignore-file[weak-password-hash]: <reason>` and `@SuppressWarnings("jakiri:weak-password-hash")` with an adjacent `// <reason>` comment.

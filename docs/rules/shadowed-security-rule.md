# shadowed-security-rule

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A path in the configuration of Spring Security that comes after a wider one. Spring Security takes the first path that fits and looks no further, so the rule for the narrow path never applies. Often that leaves an admin page open to everyone, and nothing says so.

```text
warning[shadowed-security-rule]: `hasRole(ADMIN)` never applies to `/api/admin/**`, since `/api/**` before it already does
 --> src/main/java/com/example/Security.java:12:34
   = evidence: `/api/**` says `permitAll()` (src/main/java/com/example/Security.java:11:34)
   = evidence: Spring Security takes the first path that fits
   = fix: put the rule for `/api/**` behind the more exact paths
   = legit if: the first rule is the one that counts, and this one can go — suppress with `// jakiri-ignore[shadowed-security-rule]: <reason>`
```

## Fix

```java
auth.requestMatchers("/api/admin/**").hasRole("ADMIN")
    .requestMatchers("/api/**").permitAll()
```

## When it stays silent

- Both paths have the same rule.
- The wider path is only for one HTTP method, and the narrow one is not for the same.
- A path is not written out in the code or in a constant.

## Suppression

```java
// jakiri-ignore[shadowed-security-rule]: everyone may see the old admin page
.requestMatchers("/api/admin/**").hasRole("ADMIN")
```

Also supports `// jakiri-ignore-file[shadowed-security-rule]: <reason>` and `@SuppressWarnings("jakiri:shadowed-security-rule")` with an adjacent `// <reason>` comment.

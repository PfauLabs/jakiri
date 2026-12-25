# open-redirect

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Text from a request that decides which page the browser opens next. A link to your site then leads to the site of someone else, which looks just like your login.

```text
warning[open-redirect]: `next` decides where the browser goes next, which may be the page of someone else
 --> src/main/java/com/example/Login.java:13:9
   = evidence: `next` comes from the request to `Login.login` (src/main/java/com/example/Login.java:12:17)
   = fix: only redirect to paths of this server, or compare the host with a fixed list
   = legit if: only people who may do this anyway can get here — suppress with `// jakiri-ignore[open-redirect]: <reason>`
```

## Fix

```java
response.sendRedirect(next.startsWith("/") && !next.startsWith("//") ? next : "/");
```

## When it stays silent

- The address starts with something fixed, as in `"redirect:/pages/" + page`.
- The code checks how the address starts, or compares its host.
- The code compares the text with a fixed list, matches it against a pattern, or turns it into a number, an enum or a `UUID`.

## Suppression

```java
// jakiri-ignore[open-redirect]: the proxy only lets our own addresses through
response.sendRedirect(next);
```

Also supports `// jakiri-ignore-file[open-redirect]: <reason>` and `@SuppressWarnings("jakiri:open-redirect")` with an adjacent `// <reason>` comment.

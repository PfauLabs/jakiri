# open-cors

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A server that allows every origin and also allows cookies. Any page that a user opens can then send requests to your server as that user, and read the answers.

```text
warning[open-cors]: any site can send requests with the cookies of your users and read the answers
 --> src/main/java/com/example/WebConfig.java:17:9
   = evidence: every origin is allowed here, and `Access-Control-Allow-Credentials` is on
   = evidence: the browser then lets the page of a stranger act as the user who is logged in
   = fix: list the origins of your own pages
   = legit if: logins never use cookies, so there is nothing to send — suppress with `// jakiri-ignore[open-cors]: <reason>`
```

## Fix

```java
registry.addMapping("/**")
        .allowedOrigins("https://app.example.com")
        .allowCredentials(true);
```

## When it stays silent

- The origins are listed, or come from the configuration.
- Cookies are not allowed.
- The application keeps no sessions (`SessionCreationPolicy.STATELESS`), and uses neither cookies nor `httpBasic`.
- The method asks for a mode of development, or only runs in a profile such as `dev`.
- A filter compares the `Origin` header with a list before it sends it back.

## Suppression

```java
// jakiri-ignore[open-cors]: the tokens go into a header, never into a cookie
.allowedOriginPatterns("*")
```

Also supports `// jakiri-ignore-file[open-cors]: <reason>` and `@SuppressWarnings("jakiri:open-cors")` with an adjacent `// <reason>` comment.

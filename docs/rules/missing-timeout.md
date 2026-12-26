# missing-timeout

**Profile:** slop · **Severity:** warning · **Category:** Bugs · **Precision:** 0.98 on unseen repositories (56/57, 95% CI [0.91, 1.00])

A request to another server without a limit for how long the answer may take. If the server takes the request and never answers, the thread waits forever. A few of those and the application stands still.

`java.net.http`, `URLConnection`, `RestTemplate`, `RestClient.create()` and Apache HttpClient 4 have no limit unless they are given one. A `connectTimeout` does not help, since the connection is there already.

```text
warning[missing-timeout]: this request may wait forever, since nothing limits how long the answer can take
 --> src/main/java/com/example/Weather.java:14:16
   = evidence: `Builder.build` has no limit of its own
   = evidence: a server that takes the request and never answers blocks the thread for good
   = fix: call `timeout(...)` on the builder of the request
   = legit if: the answer is a stream that stays open on purpose — suppress with `// jakiri-ignore[missing-timeout]: <reason>`
```

## Fix

```java
HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).build();
```

## When it stays silent

- Something in the method, or a method that gets the client, sets a limit.
- The builder comes from somewhere else.
- The address is that of a file in the program itself, as with `getResource` or `getResources`, also if a record of the program holds it and is never made with another address, or the caller passes a `URL`.

## Suppression

```java
// jakiri-ignore[missing-timeout]: server-sent events stay open
var request = HttpRequest.newBuilder(uri).build();
```

Also supports `// jakiri-ignore-file[missing-timeout]: <reason>` and `@SuppressWarnings("jakiri:missing-timeout")` with an adjacent `// <reason>` comment.

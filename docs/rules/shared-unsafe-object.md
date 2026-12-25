# shared-unsafe-object

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

An object that can only serve one thread, in a field that all requests share: a `SimpleDateFormat`, a `MessageDigest`, a `Cipher`, or a plain `HashMap` that requests change. Two requests at once mix up their results. There is mostly no exception, just a wrong date or a wrong hash now and then.

```text
warning[shared-unsafe-object]: requests change `FORMAT` at the same time, but a `SimpleDateFormat` can only serve one thread
 --> src/main/java/com/example/Report.java:32:16
   = evidence: `Report.today` runs for each request, and holds no lock here
   = evidence: all requests share the one `Report`
   = evidence: two calls at once mix up their results without an exception
   = fix: make a new `SimpleDateFormat` for each use
   = legit if: requests never come at the same time — suppress with `// jakiri-ignore[shared-unsafe-object]: <reason>`
```

## Fix

```java
private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
```

## When it stays silent

- The code holds a lock, or the object is in a `ThreadLocal`.
- The method only calls something that reads what never changes, such as `clone()` or `getAlgorithm()`.
- The method does not run for requests, or the framework makes a new object of the class each time.

## Suppression

```java
// jakiri-ignore[shared-unsafe-object]: the endpoint has a queue in front of it
digest.update(bytes);
```

Also supports `// jakiri-ignore-file[shared-unsafe-object]: <reason>` and `@SuppressWarnings("jakiri:shared-unsafe-object")` with an adjacent `// <reason>` comment.

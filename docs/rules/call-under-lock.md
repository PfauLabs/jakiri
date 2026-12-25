# call-under-lock

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A method that asks another server or sleeps while it holds a lock that other requests need. If the server takes five seconds, every one of them waits for five seconds, one after the other.

```text
warning[call-under-lock]: `Rates.rate` holds a lock while it waits for another server, and the other requests that need it wait as well
 --> src/main/java/com/example/Rates.java:19:20
   = evidence: `Rates.rate` calls `Rates.load` (src/main/java/com/example/Rates.java:19:20)
   = evidence: `Rates.load` calls `RestTemplate.getForObject` (src/main/java/com/example/Rates.java:25:16)
   = evidence: there is one `Rates`, so all requests share this lock
   = fix: make the request before taking the lock, and only hold it while you store the result
   = legit if: only one request at a time may do this — suppress with `// jakiri-ignore[call-under-lock]: <reason>`
```

## Fix

```java
var loaded = load();
synchronized (this) {
    rate = loaded;
}
```

## When it stays silent

- The lock is a different one for each key.
- The code does not run for requests.
- The request is more than four calls away.

## Suppression

```java
// jakiri-ignore[call-under-lock]: the other server only takes one request at a time
public synchronized String rate() {
```

Also supports `// jakiri-ignore-file[call-under-lock]: <reason>` and `@SuppressWarnings("jakiri:call-under-lock")` with an adjacent `// <reason>` comment.

# shared-request-state

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A field of a controller or a service that takes the data of a request, so that another method can read it. There is only one such object for all requests. Two requests at the same time overwrite the data of each other, and one user gets to see what belongs to the other.

```text
warning[shared-request-state]: all requests share `user`, so one of them can get the data of another
 --> src/main/java/com/example/Hello.java:20:9
   = evidence: `Hello.hello` runs for each request and keeps its own data here
   = evidence: `Hello.greeting` reads it afterwards (src/main/java/com/example/Hello.java:25:28), and another request may have changed it in between
   = evidence: there is only one `Hello` for all requests
   = fix: pass the value as a parameter and remove the field
   = legit if: requests never come at the same time — suppress with `// jakiri-ignore[shared-request-state]: <reason>`
```

## Fix

```java
public String hello(@RequestParam String name) {
    return greeting(name);
}
```

## When it stays silent

- The request that writes the field does not read it again.
- Another request reads the field without writing it, as with a setting that everyone is meant to see.
- The write holds a lock.
- The class has a scope of its own, such as `@RequestScope`.

## Suppression

```java
// jakiri-ignore[shared-request-state]: only one operator uses this page
user = name;
```

Also supports `// jakiri-ignore-file[shared-request-state]: <reason>` and `@SuppressWarnings("jakiri:shared-request-state")` with an adjacent `// <reason>` comment.

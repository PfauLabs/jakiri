# exception-cause-erasure

**Profile:** experimental · **Severity:** error · **Category:** Error discipline

`catch` block that throws a new exception without passing the caught cause to a `Throwable`-accepting constructor (or `initCause`), or pointlessly wraps an unchecked exception in `new RuntimeException(e)`.

```text
error[exception-cause-erasure]: throwing `com.example.ServiceException` without chaining caught `e` erases the stack trace
 --> src/main/java/com/example/Client.java:22:13
  |
22 |             throw new ServiceException("request failed: " + e.getMessage());
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
  = evidence: caught `java.io.IOException e` is not passed as the cause to `com.example.ServiceException`
  = evidence: `com.example.ServiceException` has a constructor accepting a `Throwable` cause
  = fix: pass `e` as the cause argument when constructing `com.example.ServiceException`
  = legit if: internal stack trace must deliberately be stripped at a security or API boundary — suppress with `// jakiri-ignore[exception-cause-erasure]: <reason>`
```

## Fix

Pass the caught exception as the `cause` argument (or rethrow unchecked exceptions directly instead of wrapping in `new RuntimeException(e)`).

## When it stays silent

- Thrown exception types with no constructor accepting a `Throwable` cause.
- Catches that chain `e`, `e.getCause()`, a helper returning a `Throwable` wrapping `e`, or `initCause(e)`.
- Narrow domain/parse translations (e.g. `NumberFormatException` → domain error) whose throw arguments do not reference `e`, or catch parameters named `ignored`/`ignore`/`_`.
- Test code and generated code.

## Suppression

```java
// jakiri-ignore[exception-cause-erasure]: strip internal cause before crossing public RPC boundary
throw new ApiException("invalid request");
```

Also supports `// jakiri-ignore-file[exception-cause-erasure]: <reason>` and `@SuppressWarnings("jakiri:exception-cause-erasure")` with an adjacent `// <reason>` comment.

# exception-cause-erasure

**Profile:** experimental · **Severity:** error · **Category:** Error discipline

Catch block throwing a new exception without chaining the caught cause, or pointlessly re-wrapping unchecked exceptions.

When a catch block constructs a new exception (`throw new ServiceException("failed: " + e.getMessage())`) without passing the caught `e` to a `Throwable`-accepting constructor (or `initCause(e)`), the original stack trace and root cause are destroyed. Also flags `catch (RuntimeException e) { throw new RuntimeException(e); }`.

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

## When it stays silent

- Thrown exception types that do not have a constructor accepting a `Throwable` cause.
- Catch blocks that chain the cause via `e`, `e.getCause()`, a helper returning a `Throwable` wrapping `e`, or `initCause(e)`.
- Narrow domain or parse translations (e.g. `NumberFormatException` → domain error) that do not reference `e` in the thrown exception's arguments, or catch variables named `ignored` / `ignore` / `_`.
- Test code and generated code.

## When the finding is wrong

```java
// jakiri-ignore[exception-cause-erasure]: strip internal cause before crossing public RPC boundary
throw new ApiException("invalid request");
```

Use `// jakiri-ignore-file[exception-cause-erasure]: <reason>` to suppress the rule for an entire file.

# write-only-state

**Profile:** slop · **Severity:** error · **Category:** State · **Precision:** 1.00 (39 TP / 0 FP, 95% CI [0.91, 1.00] across 5 corpus repos)

Field or collection written to but never read.

Catches fields, caches, counters, and internal `Map`/`List`/`Set`/`AtomicReference` instances that receive assignments or mutations (`put`, `add`, `set`) across the build while nothing ever reads them.

```text
error[write-only-state]: field `com.example.Cache.auditLog` is written 3 time(s) but never read
 --> src/main/java/com/example/Cache.java:7:32
  |
7 |     private final List<String> auditLog = new ArrayList<>();
  |                                ^^^^^^^^
  = evidence: 3 write/mutation site(s) and 0 reads across all modules and tests
  = fix: delete field `auditLog` and its dead writes, or read the stored value where intended
  = legit if: read reflectively by a serializer, ORM, or debugger/JMX tool — suppress with `// jakiri-ignore[write-only-state]: <reason>`
```

## Fixing automatically

When the field is `private` and its initializer and all write statements are side-effect free, `jakiri fix` deletes both the field declaration and every dead write statement, verifying with `javac`.

## When it stays silent

- Fields on dead classes (reported once on the class by `unwired-code`).
- Published API fields, `serialVersionUID`, annotated fields (DI/ORM/JSON), config classes (covered by `inert-config-field`), and classes with `native` (JNI) methods.
- Mutable collections/objects passed in from a caller via constructor/method parameter and mutated (observed by the caller).
- Compound updates (`x += 1`, `x++`), which both read and write.

## When the finding is wrong

```java
// jakiri-ignore[write-only-state]: inspected by JMX agent at runtime
private volatile long lastReloadEpoch;
```

Use `// jakiri-ignore-file[write-only-state]: <reason>` to suppress the rule for an entire file.

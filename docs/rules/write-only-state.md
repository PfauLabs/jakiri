# write-only-state

**Profile:** slop · **Severity:** error · **Category:** State · **Precision:** 1.00 (39/39, 95% CI [0.91, 1.00]) · **Autofix:** yes

Fields and internal collections (`Map`, `List`, `Set`, `AtomicReference`) written or mutated across the build but never read anywhere, tests included.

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

## Fix

Delete the field and its dead writes, or read the stored value where it was meant to be used.

**Autofix:** `jakiri fix` deletes `private` fields and all their dead write statements when the initializer and every write are side-effect free, verified with `javac`.

## When it stays silent

- Fields on unreachable classes (reported once on the class by `unwired-code`).
- Published API fields, `serialVersionUID`, framework-bound fields (`[models.roots] binding_annotations` / `entry_annotations` from built-in or user Library Models), reflective payload DTOs (`[models.reflection] payload_param_annotations`), config classes (covered by `inert-config-field`), and classes with `native` (JNI) methods.
- Non-static fields of `jdk.jfr.Event` subclasses, non-static non-transient fields of JDK `Serializable` serialization proxies (declaring `readResolve()` without a custom `writeObject(ObjectOutputStream)`), and fields directly annotated with `@SuppressWarnings("unused")` / `"FieldCanBeLocal"` / `"UnusedVariable"` / `"UnusedDeclaration"`.
- Mutable collections/objects passed in from a caller via a constructor or method parameter and mutated there.
- Compound updates (`x += 1`, `x++`), which both read and write.

## Suppression

```java
// jakiri-ignore[write-only-state]: inspected by JMX agent at runtime
private volatile long lastReloadEpoch;
```

Also supports `// jakiri-ignore-file[write-only-state]: <reason>` and `@SuppressWarnings("jakiri:write-only-state")` with an adjacent `// <reason>` comment.

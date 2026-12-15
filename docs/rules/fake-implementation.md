# fake-implementation

**Profile:** experimental · **Severity:** error · **Category:** Dead & hollow layers

Reachable production method with a placeholder or TODO stub body.

Flags live production methods that throw `UnsupportedOperationException` / `NotImplementedError` / `NotImplementedException` placeholders, return trivial constants beside a `TODO`/`FIXME` comment, or leave a body empty with a `TODO`.

```text
error[fake-implementation]: reachable production method `com.example.Billing.refund` has a placeholder implementation
 --> src/main/java/com/example/Billing.java:14:17
  |
14 |     public void refund(String orderId) {
  |                 ^^^^^^
  = evidence: throws UnsupportedOperationException placeholder
  = fix: implement `refund` or remove it if the feature is not supported
  = legit if: intentionally unsupported operation on a read-only/immutable implementation — suppress with `// jakiri-ignore[fake-implementation]: <reason>`
```

## When it stays silent

- Test code, abstract classes, unreachable methods (covered by `unwired-code`), and generated code.
- `@Override` methods throwing `UnsupportedOperationException` without a `TODO`/`FIXME`/`not implemented` marker (e.g. read-only `Iterator.remove()`, `ListIterator.set()`, or no-op implementations).
- `Immutable*` / `Unmodifiable*` / `ReadOnly*` / `Noop*` / `Empty*` owners or messages explicitly stating an operation is not supported.
- Empty `@Override` no-op hooks (listeners/adapters) without a `TODO` marker.

## When the finding is wrong

```java
// jakiri-ignore[fake-implementation]: immutable view intentionally rejects mutation
public void clear() { throw new UnsupportedOperationException("read-only"); }
```

Use `// jakiri-ignore-file[fake-implementation]: <reason>` to suppress the rule for an entire file.

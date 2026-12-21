# fake-implementation

**Profile:** experimental · **Severity:** error · **Category:** Dead & hollow layers

Live production method whose body is a placeholder stub: throws `UnsupportedOperationException` / `NotImplementedError` / `NotImplementedException`, returns a trivial literal beside a `TODO`/`FIXME`, or is empty with a `TODO`.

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

## Fix

Implement the method, or delete it if the feature is not supported.

## When it stays silent

- Test code, abstract classes, unreachable methods (covered by `unwired-code`), and generated code.
- `@Override` methods throwing `UnsupportedOperationException` without a `TODO`/`FIXME`/`not implemented` marker (e.g. read-only `Iterator.remove()`), and `private`/`protected` bare-`UnsupportedOperationException` helpers called exclusively by `@Override` methods.
- Declarations in JDK boot-reserved packages (`java.*`, `jdk.*`).
- `Immutable*`/`Unmodifiable*`/`ReadOnly*`/`Noop*`/`Empty*` owners, or messages stating the operation is intentionally unsupported.
- Empty `@Override` no-op hooks (listeners/adapters) without a `TODO` marker.

## Suppression

```java
// jakiri-ignore[fake-implementation]: immutable view intentionally rejects mutation
public void clear() { throw new UnsupportedOperationException("read-only"); }
```

Also supports `// jakiri-ignore-file[fake-implementation]: <reason>` and `@SuppressWarnings("jakiri:fake-implementation")` with an adjacent `// <reason>` comment.

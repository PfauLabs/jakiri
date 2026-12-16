# overwide-contract

**Profile:** experimental · **Severity:** error · **Category:** Overwide interfaces · **Autofix:** yes

Internal `@Nullable` or `Optional<T>` parameter or return type where every call site passes a non-null / `Optional.of(...)` value, or every return path is always non-null / `Optional.of(...)`.

```text
error[overwide-contract]: parameter `user` of `com.example.Greeter.greet` is `@Nullable` but every caller passes a non-null value
 --> src/main/java/com/example/Greeter.java:8:26
  |
8 |     static String greet(@Nullable String user) {
  |                         ^^^^^^^^^^^^^^^^^^^^^
  = evidence: checked 4 call site(s) across the build; 0 pass null or a nullable expression
  = fix: remove `@Nullable` from parameter `user` and delete dead null checks in `greet`
  = legit if: a caller outside this build or future caller may pass null — suppress with `// jakiri-ignore[overwide-contract]: <reason>`
```

## Fix

Remove `@Nullable` or unwrap `Optional<T>` to `T`, and delete dead null/presence branches.

**Autofix:** `jakiri fix` strips redundant `@Nullable` annotations and verifies with `javac`.

## When it stays silent

- Published library APIs, `@Override` methods, and methods overridden by subtypes.
- Methods referenced as method references (`Foo::bar`), where call arguments cannot be inspected.
- Parameters where any caller passes `null`, a nullable expression, or an expression of unknown nullability.
- `Optional<T>` parameters/returns where any call may pass `Optional.empty()`/`Optional.ofNullable(...)` or any return path may be empty.

## Suppression

```java
// jakiri-ignore[overwide-contract]: null represents anonymous user for upcoming guest mode
static String greet(@Nullable String user) { ... }
```

Also supports `// jakiri-ignore-file[overwide-contract]: <reason>` and `@SuppressWarnings("jakiri:overwide-contract")` with an adjacent `// <reason>` comment.

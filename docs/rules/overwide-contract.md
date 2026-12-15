# overwide-contract

**Profile:** experimental · **Severity:** error · **Category:** Overwide interfaces

`@Nullable` or `Optional` parameter/return that is always non-null or always present.

Agents frequently mark internal parameters or return types `@Nullable` or wrap them in `Optional<T>` "just in case", forcing every caller or callee into defensive null/presence handling that can never trigger. `overwide-contract` checks every call site and return path across the entire build.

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

## Fixing automatically

`jakiri fix` strips redundant `@Nullable` annotations and verifies the resulting code with `javac`.

## When it stays silent

- Published library APIs, overrides, and methods overridden by subtypes.
- Methods referenced via method references (where arguments cannot be inspected at call sites).
- Parameters where at least one caller passes `null`, a `@Nullable` value, or an expression of unknown nullability.
- `Optional` parameters/returns where any call passes `Optional.empty()` / `Optional.ofNullable(...)` or any return path may be empty.

## When the finding is wrong

```java
// jakiri-ignore[overwide-contract]: null represents anonymous user for upcoming guest mode
static String greet(@Nullable String user) { ... }
```

Use `// jakiri-ignore-file[overwide-contract]: <reason>` to suppress the rule for an entire file.

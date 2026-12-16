# lombok-accessor

**Profile:** lombok · **Severity:** info · **Category:** Lombok

Hand-written trivial getter (`getX()`, `isX()`, fluent `x()`) and setter (`setX(v)`, chained `setX(v)`, fluent `x(v)`) methods in Lombok-enabled modules, grouped per class. Because severity is `info`, findings are reported without failing the exit code.

```text
info[lombok-accessor]: 2 hand-written trivial accessor(s) in `com.example.Account` can use Lombok `@Getter`/`@Setter`
 --> src/main/java/com/example/Account.java:10:19
  |
10 |     public String getId() {
   |                   ^^^^^
   = evidence: trivial accessor method(s): getId(), setStatus()
   = evidence: Lombok is present on this unit's annotation processor path
   = fix: replace the hand-written accessor(s) with field-level `@Getter` on `id` and field-level `@Setter` on `status`
   = legit if: explicit accessors are kept for Javadoc, debugging breakpoints, or non-standard visibility — suppress with `// jakiri-ignore[lombok-accessor]: <reason>`
```

## Fix

Replace the hand-written getters/setters with class-level or field-level `@Getter` / `@Setter` (adding `@Accessors(fluent = true)` or `@Accessors(chain = true)` when fluent/chained accessors are used).

## When it stays silent

- Modules without Lombok on the annotation processor path.
- Classes already handled by `class-could-be-record`, `lombok-utility-class`, or `lombok-data-class`, or already annotated with `@Getter`/`@Setter`/`@Data`/`@Value`.
- Accessors with `@Override`, custom annotations, `synchronized`, type widening, defensive copying, or custom logic.

## Suppression

```java
// jakiri-ignore[lombok-accessor]: accessor carries API Javadoc
public String getId() { return id; }
```

Also supports `// jakiri-ignore-file[lombok-accessor]: <reason>` and `@SuppressWarnings("jakiri:lombok-accessor")` with an adjacent `// <reason>` comment.

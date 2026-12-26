# lombok-standard-methods

**Profile:** lombok · **Severity:** info · **Category:** Lombok

Hand-written boilerplate `equals`/`hashCode` and `toString` implementations in Lombok-enabled modules, grouped per class. Because severity is `info`, findings are reported without failing the exit code.

```text
info[lombok-standard-methods]: hand-written boilerplate `equals`/`hashCode` and `toString` in `com.example.Token` can use Lombok `@EqualsAndHashCode` and `@ToString`
 --> src/main/java/com/example/Token.java:14:20
  |
14 |     public boolean equals(Object o) {
   |                    ^^^^^^
   = evidence: standard field-by-field `equals`/`hashCode` and `toString` implementation
   = evidence: Lombok is present on this unit's annotation processor path
   = fix: annotate `Token` with `@EqualsAndHashCode` and `@ToString` and delete the hand-written boilerplate method(s)
   = legit if: exact `toString` format or custom equality semantics are depended on by callers or tests — suppress with `// jakiri-ignore[lombok-standard-methods]: <reason>`
```

## Fix

Annotate the class with `@EqualsAndHashCode` and/or `@ToString` (specifying `callSuper` if extending a non-`Object` superclass) and delete the hand-written boilerplate methods.

## When it stays silent

- Modules without Lombok on the annotation processor path.
- Classes handled by `class-could-be-record`, `lombok-utility-class`, or `lombok-data-class`, or already carrying `@EqualsAndHashCode`/`@ToString`/`@Data`/`@Value`.
- JPA `@Entity`/`@MappedSuperclass`/`@Embeddable` classes.
- Custom `equals`/`hashCode` comparing a subset of fields or custom `toString` formats (e.g. `host + ":" + port`).
- A `toString` that leaves out or masks a field, since `@ToString` would print it.

## Suppression

```java
// jakiri-ignore[lombok-standard-methods]: exact toString format asserted by wire tests
@Override public String toString() { ... }
```

Also supports `// jakiri-ignore-file[lombok-standard-methods]: <reason>` and `@SuppressWarnings("jakiri:lombok-standard-methods")` with an adjacent `// <reason>` comment.

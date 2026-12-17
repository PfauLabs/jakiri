# lombok-data-class

**Profile:** lombok · **Severity:** warning · **Category:** Lombok

Boilerplate data-carrier classes in Lombok-enabled modules that cannot be Java `record`s (mutable DTOs, pre-Java-16 immutable carriers, classes extending a superclass, or published JavaBean APIs) and can use `@Data` or `@Value`.

```text
warning[lombok-data-class]: mutable data-carrier class `com.example.UserForm` can use Lombok `@Data`
 --> src/main/java/com/example/UserForm.java:3:14
  |
3 | public class UserForm {
  |              ^^^^^^^^
  = evidence: 2 instance field(s) covered by 4 hand-written trivial accessor(s)
  = evidence: Lombok is present on this unit's annotation processor path
  = fix: annotate `UserForm` with `@Data` and remove the boilerplate accessors/constructors/Object methods
  = legit if: the class requires custom equality, lazy mutation, or JPA/ORM proxy semantics — suppress with `// jakiri-ignore[lombok-data-class]: <reason>`
```

## Fix

Annotate mutable data carriers with `@Data` and immutable non-record data carriers with `@Value` (adding `@Accessors(fluent = true)` / `@Accessors(chain = true)` or `@EqualsAndHashCode(callSuper = ...)` when noted).

## When it stays silent

- Modules without Lombok on the annotation processor path.
- Classes eligible for `class-could-be-record` (prefer a native Java `record` on Java 16+).
- Classes already annotated with `@Data` or `@Value`, JPA `@Entity`/`@MappedSuperclass`/`@Embeddable` classes (where `@Data` breaks lazy loading), utility classes, and framework services/beans.

## Suppression

```java
// jakiri-ignore[lombok-data-class]: custom mutable lifecycle hooks planned
public class UserForm { ... }
```

Also supports `// jakiri-ignore-file[lombok-data-class]: <reason>` and `@SuppressWarnings("jakiri:lombok-data-class")` with an adjacent `// <reason>` comment.

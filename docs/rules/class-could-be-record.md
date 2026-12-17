# class-could-be-record

**Profile:** slop · **Severity:** warning · **Category:** Boilerplate

Immutable data-carrier classes (on Java 16+) extending `java.lang.Object` with 0 subclasses across the entire build that can be replaced with a Java `record`.

```text
warning[class-could-be-record]: immutable data-carrier class `com.example.Point` can be replaced with a Java `record`
 --> src/main/java/com/example/Point.java:3:14
  |
3 | public class Point {
  |              ^^^^^
  = evidence: 2 final instance field(s), extends `java.lang.Object`, 0 subclasses across all modules and tests
  = evidence: Java 21 unit; all fields exposed as a data carrier with record-compatible constructor(s)
  = fix: convert `Point` to `record Point(...)` and update internal `getX()`/`isX()` call sites to record component accessors `x()`
  = legit if: the class needs subclassing, lazy/cached mutable fields, or binary-compatible JavaBean getters — suppress with `// jakiri-ignore[class-could-be-record]: <reason>`
```

## Fix

Convert the class to a Java `record` (using a compact constructor for any parameter null/range validation or defensive `List.copyOf` copies).

## When it stays silent

- Units targeting Java < 16.
- Abstract, sealed, non-static inner classes, classes extending a non-`Object` superclass, or classes with any subclass in production or test code.
- Encapsulated helpers/services with `private final` fields not exposed as a data carrier (every field must be exposed via a getter or `public final`), or fields with inline initializers, mutable collections, `volatile`/`transient`, or resource/lock/atomic/logger types.
- Published library APIs whose getters use `getX()`/`isX()` (converting to a record would break binary/source compatibility).
- JPA entities, Spring/Micronaut/CDI beans, classes already using `@Value`/`@Data`/`@Builder`, or classes with custom serialization, `synchronized` members, or restrictive constructors.

## Suppression

```java
// jakiri-ignore[class-could-be-record]: binary-compatible JavaBean API required by external templates
public final class Point { ... }
```

Also supports `// jakiri-ignore-file[class-could-be-record]: <reason>` and `@SuppressWarnings("jakiri:class-could-be-record")` with an adjacent `// <reason>` comment.

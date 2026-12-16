# lombok-utility-class

**Profile:** lombok · **Severity:** warning · **Category:** Lombok

Static-only utility classes in Lombok-enabled modules (0 instance members, 0 subclasses) with a private constructor or `final` modifier and 0 `new` instantiations across the build.

```text
warning[lombok-utility-class]: static-only utility class `com.example.Strings` can use Lombok `@UtilityClass`
 --> src/main/java/com/example/Strings.java:3:14
  |
3 | public final class Strings {
  |                    ^^^^^^^
  = evidence: 0 static field(s), 2 static method(s), 0 instance members, 0 subclasses
  = evidence: hand-written private no-arg constructor preventing instantiation
  = fix: annotate `Strings` with `@lombok.experimental.UtilityClass` and remove the hand-written private constructor
  = legit if: the class needs custom instantiation, reflection, or avoids experimental Lombok annotations — suppress with `// jakiri-ignore[lombok-utility-class]: <reason>`
```

## Fix

Annotate the class with `@lombok.experimental.UtilityClass` and delete the hand-written private constructor.

## When it stays silent

- Modules without Lombok on the annotation processor path.
- Classes already annotated with `@UtilityClass` (never complains about `static` modifiers on its members).
- Entry-point classes containing `public static void main(String[] args)`, framework beans, classes extending a superclass or implementing interfaces, or classes instantiated with `new`.

## Suppression

```java
// jakiri-ignore[lombok-utility-class]: team avoids lombok.experimental annotations
public final class Strings { ... }
```

Also supports `// jakiri-ignore-file[lombok-utility-class]: <reason>` and `@SuppressWarnings("jakiri:lombok-utility-class")` with an adjacent `// <reason>` comment.

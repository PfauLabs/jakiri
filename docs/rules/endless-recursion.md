# endless-recursion

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Methods that call each other in a circle on every way through them. The first call ends with a `StackOverflowError`. Often it was meant to be another method with the same name.

The compiler and Error Prone see a method that only calls itself. jakiri follows the circle through several methods and past conditions.

```text
warning[endless-recursion]: `Page.describe` always ends with a `StackOverflowError`
 --> src/main/java/com/example/Page.java:22:30
   = evidence: `Page.describe` calls `Page.render` (src/main/java/com/example/Page.java:22:30)
   = evidence: `Page.render` calls `Page.describe` (src/main/java/com/example/Page.java:18:29)
   = fix: call the method that does the work, which may be another one with the same name
   = legit if: one of the calls always throws — suppress with `// jakiri-ignore[endless-recursion]: <reason>`
```

## Fix

Give one of the methods a way out, or call the one that does the work.

## When it stays silent

- Some way through one of the methods leads to its end.
- A call may run several implementations.

## Suppression

```java
// jakiri-ignore[endless-recursion]: the test wants the exception
String describe() {
```

Also supports `// jakiri-ignore-file[endless-recursion]: <reason>` and `@SuppressWarnings("jakiri:endless-recursion")` with an adjacent `// <reason>` comment.

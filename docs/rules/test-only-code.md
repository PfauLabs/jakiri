# test-only-code

**Profile:** experimental · **Severity:** warning · **Category:** Dead code

A production class or method that only tests use: written, tested and never wired in, such as a cleanup job that nothing schedules. [`unwired-code`](unwired-code.md) takes tests for entry points, so to it this code is alive.

```text
warning[test-only-code]: method `com.example.UploadStore.cleanupOldFiles` is used only by tests
  --> src/main/java/com/example/UploadStore.java:31:17
   |
31 |     public void cleanupOldFiles() {
   |                 ^^^^^^^^^^^^^^^
   = evidence: 3 reference(s) from tests: src/test/java/com/example/UploadStoreTest.java:18:9, src/test/java/com/example/UploadStoreTest.java:27:9, src/test/java/com/example/UploadStoreTest.java:35:9
   = evidence: production code does not mention it
   = fix: call `cleanupOldFiles` from the production code it was written for, or delete it together with its tests
   = legit if: it is a deliberate test hook, or something jakiri cannot see calls it — suppress with `// jakiri-ignore[test-only-code]: <reason>`
```

## Fix

Call the code from where it was meant to be used, or delete it together with its tests. If the evidence names production code that mentions it, that code never runs either: start there.

## When it stays silent

- An entry point, a framework or published API reaches it. A method with an annotation jakiri does not know, such as `@Tool`, counts as one a framework calls.
- Test hooks: names such as `clearForTests`, annotations such as `@VisibleForTesting`, a comment that says it is for tests, and package-private methods.
- Accessors, overrides, `equals`, `hashCode`, `toString` and serialization methods.
- Projects that exist for the tests of others, and modules without an entry point that nothing in the build depends on, whose users are elsewhere.

A class that only tests use is reported once, without its methods.

## Suppression

```java
// jakiri-ignore[test-only-code]: called from the operations console
public void cleanupOldFiles() { ... }
```

Also supports `// jakiri-ignore-file[test-only-code]: <reason>` and `@SuppressWarnings("jakiri:test-only-code")` with an adjacent `// <reason>` comment.

# leftover-temp-file

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A temporary file or folder that a method makes and nobody deletes. Java does not do that either, so each call leaves one more file. Sooner or later the disk is full.

```text
warning[leftover-temp-file]: nothing deletes this temporary file, so each call leaves one more on the disk
 --> src/main/java/com/example/Uploads.java:18:20
   = evidence: `Uploads.size` neither deletes the file nor hands it to anyone who could
   = evidence: Java does not delete temporary files by itself, and a container has no job that does
   = fix: delete it in a `finally` with `Files.deleteIfExists`
   = legit if: the file has to stay for somebody to look at — suppress with `// jakiri-ignore[leftover-temp-file]: <reason>`
```

## Fix

```java
var file = Files.createTempFile("upload", ".bin");
try {
    Files.write(file, data);
    return convert(file);
} finally {
    Files.deleteIfExists(file);
}
```

## When it stays silent

- The method deletes or moves the file, or calls `deleteOnExit()`.
- The method returns the file, keeps it in a field, or gives it to another method.

## Suppression

```java
// jakiri-ignore[leftover-temp-file]: support asks for this file
Files.createTempFile("crash", ".txt");
```

Also supports `// jakiri-ignore-file[leftover-temp-file]: <reason>` and `@SuppressWarnings("jakiri:leftover-temp-file")` with an adjacent `// <reason>` comment.

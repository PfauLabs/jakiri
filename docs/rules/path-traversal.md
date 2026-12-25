# path-traversal

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Text from a request, or the name of an entry in an archive, that decides which file is read or written. With `../` in it the path leads out of the folder. For archives this is known as Zip Slip.

```text
warning[path-traversal]: `MultipartFile.getOriginalFilename` decides which file this is, and `../` in it leads out of the folder
 --> src/main/java/com/example/Uploads.java:22:9
   = evidence: `MultipartFile.getOriginalFilename` returns what the client sent (src/main/java/com/example/Uploads.java:22:39)
   = fix: `normalize()` the whole path and check that it still `startsWith` the folder
   = legit if: only people who may do this anyway can get here — suppress with `// jakiri-ignore[path-traversal]: <reason>`
```

## Fix

```java
var target = folder.resolve(file.getOriginalFilename()).normalize();
if (!target.startsWith(folder)) {
    throw new IOException("outside of the folder");
}
file.transferTo(target);
```

## When it stays silent

- The code compares the text with a fixed list, matches it against a pattern, or turns it into a number, an enum or a `UUID`.
- A method of the project does that check and throws.
- The path is compared with the folder, or only its last part is used, as with `getFileName()`.
- The text is one segment of the URL (`@PathVariable`), which cannot have a slash in it.
- The text follows other letters, as in `"user-" + name`. There is no folder `user-..`.
- An archive is only read.

## Suppression

```java
// jakiri-ignore[path-traversal]: the tool runs on the machine of the one who calls it
Files.readString(Path.of(request.path()));
```

Also supports `// jakiri-ignore-file[path-traversal]: <reason>` and `@SuppressWarnings("jakiri:path-traversal")` with an adjacent `// <reason>` comment.

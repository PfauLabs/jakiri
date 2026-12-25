# missing-owner-check

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A request gets to a record by its number, and nothing looks at whose record it is, although other methods for the same kind of record do. Whoever is logged in can then go through the numbers and see what belongs to others. This is known as IDOR.

```text
warning[missing-owner-check]: anyone can read every `Note` here by its number, since nothing looks at the owner
 --> src/main/java/com/example/Notes.java:21:16
   = evidence: the number comes from the request to `NoteController.read` (src/main/java/com/example/NoteController.java:18:5)
   = evidence: `Notes.rename` compares `Note.getUserId` (src/main/java/com/example/Notes.java:34:13), and 1 more does too
   = fix: compare the owner with the user who is logged in, or load the record with both: `findByIdAndUserId`
   = legit if: everyone may see these, or a filter in front decides — suppress with `// jakiri-ignore[missing-owner-check]: <reason>`
```

## Fix

```java
notes.findByIdAndUserId(id, currentUser.id()).orElseThrow();
```

## When it stays silent

- Fewer than two other methods compare the owner of such a record.
- The method only reads, and the others only compare the owner before a change. Then everyone may read these records on purpose.
- Something on the way from the handler checks rights: an annotation such as `@PreAuthorize`, or a method such as `checkAccess` or `hasUser`.
- The path or the class of the handler has `admin`, `internal` or `backoffice` in its name, since a rule for the whole path tends to protect these.

## Suppression

```java
// jakiri-ignore[missing-owner-check]: shelves are public
return shelves.findById(id).orElseThrow();
```

Also supports `// jakiri-ignore-file[missing-owner-check]: <reason>` and `@SuppressWarnings("jakiri:missing-owner-check")` with an adjacent `// <reason>` comment.

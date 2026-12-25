# unguarded-endpoint

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A handler that changes something and checks no rights, in a class where nearly all others have `@PreAuthorize`, `@Secured` or the like. Mostly it was added later and the annotation was forgotten.

```text
warning[unguarded-endpoint]: `remove` checks no rights, as 3 of the 4 handlers in this class do
 --> src/main/java/com/example/Users.java:30:16
   = evidence: `add` has `@PreAuthorize` (src/main/java/com/example/Users.java:13:16)
   = evidence: neither the method nor what it calls asks who the user is
   = fix: add the annotation with the right that it takes
   = legit if: everyone may call it, or the configuration guards its path — suppress with `// jakiri-ignore[unguarded-endpoint]: <reason>`
```

## Fix

```java
@PreAuthorize("hasRole('ADMIN')")
@DeleteMapping("/{id}")
public void remove(@PathVariable long id) {
```

## When it stays silent

- Fewer than three handlers of the class check rights, or more than a quarter do not.
- The class has the annotation itself.
- The handler only reads, or never gets to the database.
- It takes the user as a parameter, or it or a method that it calls asks who the user is.

## Suppression

```java
// jakiri-ignore[unguarded-endpoint]: everyone may leave a comment
@PostMapping("/comments")
```

Also supports `// jakiri-ignore-file[unguarded-endpoint]: <reason>` and `@SuppressWarnings("jakiri:unguarded-endpoint")` with an adjacent `// <reason>` comment.

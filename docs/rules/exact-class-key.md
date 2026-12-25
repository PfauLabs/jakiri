# exact-class-key

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A map that is asked for `x.getClass()`, while a class with an entry has a subclass without one. For an object of the subclass the map has no answer, and the code goes on as if the class were unknown.

Keycloak had such a map with the code that removes secrets from its answers. For objects of a subclass it found nothing, and the secrets stayed in.

```text
warning[exact-class-key]: objects of `Admin` find nothing in `CLEANERS`, which has an entry for `User`
 --> src/main/java/com/example/Secrets.java:52:16
   = evidence: `CLEANERS` has entries for 4 classes, `User` among them, and is asked for exactly `getClass()`
   = evidence: `com.example.Admin` extends `com.example.User` and has no entry
   = fix: look the superclasses up as well, or add an entry for `Admin`
   = legit if: objects of the subclass never get here — suppress with `// jakiri-ignore[exact-class-key]: <reason>`
```

## Fix

```java
for (Class<?> type = x.getClass(); type != null; type = type.getSuperclass()) {
    var cleaner = CLEANERS.get(type);
    if (cleaner != null) {
        return cleaner;
    }
}
```

## When it stays silent

- Every subclass in the project has an entry of its own.
- Only an interface or a class of a library has an entry.
- The entries are not written as class literals.

## Suppression

```java
// jakiri-ignore[exact-class-key]: admins are cleaned elsewhere
return CLEANERS.get(user.getClass());
```

Also supports `// jakiri-ignore-file[exact-class-key]: <reason>` and `@SuppressWarnings("jakiri:exact-class-key")` with an adjacent `// <reason>` comment.

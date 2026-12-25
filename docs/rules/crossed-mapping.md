# crossed-mapping

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A property that gets the value of another one, while the source has one of its own name that nothing reads. It comes from copying a line and changing only half of it.

```text
warning[crossed-mapping]: `city` gets the value of `street`, and nothing reads the `city` of the source
 --> src/main/java/com/example/Addresses.java:46:9
   = evidence: `street` is copied to its own place as well
   = evidence: `Address` has a `city` of the same type
   = fix: copy `city`
   = legit if: both are meant to be the same — suppress with `// jakiri-ignore[crossed-mapping]: <reason>`
```

## Fix

```java
dto.setStreet(address.getStreet());
dto.setCity(address.getCity());
```

**Autofix:** `jakiri fix` calls the right getter.

## When it stays silent

- The source has no property of that name and type, or the method reads it.
- Fewer than two properties go to their own place.

## Suppression

```java
// jakiri-ignore[crossed-mapping]: the old system only knows the street
dto.setCity(address.getStreet());
```

Also supports `// jakiri-ignore-file[crossed-mapping]: <reason>` and `@SuppressWarnings("jakiri:crossed-mapping")` with an adjacent `// <reason>` comment.

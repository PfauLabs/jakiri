# identity-lookup

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A lookup with an object that was just made, in a class without `equals`. Such an object only equals itself, so `get`, `contains` or `remove` never find anything.

```text
warning[identity-lookup]: `get` never finds this new `Point`, since the class has no `equals`
 --> src/main/java/com/example/Grid.java:36:16
   = evidence: the object is made right here (src/main/java/com/example/Grid.java:36:26)
   = evidence: without `equals`, an object only equals itself
   = fix: write `equals` and `hashCode`, or make `Point` a record
   = legit if: the lookup is meant to find nothing — suppress with `// jakiri-ignore[identity-lookup]: <reason>`
```

## Fix

```java
record Point(int x, int y) {}
```

## When it stays silent

- The class or a superclass has `equals`, is a record or an enum, or gets it from Lombok.
- The object comes from somewhere else, so it may be the same one.

## Suppression

```java
// jakiri-ignore[identity-lookup]: checks that nothing is there
assert !points.contains(new Point(1));
```

Also supports `// jakiri-ignore-file[identity-lookup]: <reason>` and `@SuppressWarnings("jakiri:identity-lookup")` with an adjacent `// <reason>` comment.

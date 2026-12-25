# immutable-modified

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A call that changes a collection which cannot be changed, such as one from `List.of`, `Stream.toList` or `Collections.unmodifiableMap`. It throws `UnsupportedOperationException` whenever it runs.

The collection may come from another method. jakiri follows it from where it is made to where something changes it.

```text
warning[immutable-modified]: `List.add` fails here, because the collection is immutable
 --> src/main/java/com/example/Orders.java:31:9
   = evidence: a collection from `Stream.toList` throws `UnsupportedOperationException` when something changes it
   = evidence: `Orders.open` returns one: `Stream.toList` (src/main/java/com/example/Orders.java:18:16)
   = fix: copy the collection before changing it, as in `new ArrayList<>(items)`, or return one that can change
   = legit if: the immutable collection never gets here — suppress with `// jakiri-ignore[immutable-modified]: <reason>`
```

## Fix

```java
var orders = new ArrayList<>(open());
orders.add(draft);
```

**Autofix:** `jakiri fix` makes the variable start with a copy if the collection is in one.

## When it stays silent

- The collection is a copy, or may also come from a place that makes a mutable one, in the same method.
- The call does nothing to an empty collection, and the collection is always empty: `Collections.emptyList().clear()`.
- Code outside of the project may override the method that returns the collection.

## Suppression

```java
// jakiri-ignore[immutable-modified]: the test wants the exception
names().add("x");
```

Also supports `// jakiri-ignore-file[immutable-modified]: <reason>` and `@SuppressWarnings("jakiri:immutable-modified")` with an adjacent `// <reason>` comment.

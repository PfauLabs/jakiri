# lossy-copy

**Profile:** experimental · **Severity:** error · **Category:** State

A copy constructor, a `copy()` method or a `Builder(T from)` constructor that carries over most properties one by one and misses one that production code sets and reads. Whoever works on the copy silently gets the default instead. This is what happens when a property is added and the copy is forgotten.

```text
error[lossy-copy]: copy constructor `com.example.Query.Query` copies 7 properties of `Query` but not `sharing`
  --> src/main/java/com/example/Query.java:24:12
   |
24 |     public Query(Query from) {
   |            ^^^^^
   = evidence: `sharing` is set at src/main/java/com/example/Query.java:81:9
   = evidence: and read at src/main/java/com/example/QueryEngine.java:159:13, where a copy has the default
   = fix: copy `sharing` too, or say in a comment why a copy starts without it
   = legit if: a copy is meant to start without it — suppress with `// jakiri-ignore[lossy-copy]: <reason>`
```

## Fix

Copy the property too. If a copy is meant to start without it, say so in the suppression.

## When it stays silent

- The copy carries over fewer than three properties, or less than 60 percent of them.
- `super.clone()`, a mapper or a method reference may copy the rest.
- The property is `final`, `transient`, annotated, starts with a computed value, or names identity (`id`, `uuid`, `created`, `version`, `parent`).
- Only the class itself sets it: caches and other state that a copy works out again.
- Every caller sets the property on the copy, or the method says what it leaves out (`copyWithoutPassword`).
- Records and Lombok's `toBuilder`, which cannot forget a component.

## Suppression

```java
// jakiri-ignore[lossy-copy]: the trace belongs to one delivery
Message(Message other) { ... }
```

Also supports `// jakiri-ignore-file[lossy-copy]: <reason>` and `@SuppressWarnings("jakiri:lossy-copy")` with an adjacent `// <reason>` comment.

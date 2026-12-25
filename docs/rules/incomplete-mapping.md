# incomplete-mapping

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A method that fills one object from another property by property, such as `toDto()`, `mutate()` or a builder chain, and leaves out a property that both objects have. This is what happens when a property is added later and the mapping is forgotten. Nothing fails: the target just has null or the default.

In Kestra, a flow lost its worker queue this way, since `toFlow()` copied 24 properties and not the new 25th.

```text
warning[incomplete-mapping]: `FlowWithSource.toFlow` copies 12 properties of `Flow` to `FlowBuilder` but not `workerSelector`, which both have
 --> src/main/java/com/example/FlowWithSource.java:17:5
   = evidence: `Flow.getWorkerSelector` (src/main/java/com/example/Flow.java:120:32)
   = evidence: `FlowBuilder.workerSelector` (src/main/java/com/example/Flow.java:30:1)
   = fix: copy `workerSelector` too, or say in a comment why it is left out
   = legit if: the target is meant to go without it — suppress with `// jakiri-ignore[incomplete-mapping]: <reason>`
```

## Fix

```java
return Flow.builder()
        .id(id)
        .tasks(tasks)
        // …
        .workerSelector(workerSelector)
        .build();
```

## When it stays silent

- Fewer than five properties are copied, or less than 80 percent of those that both have.
- The two properties have different types, or one of them is `@Deprecated`.
- The method uses the property in any other way, or a caller sets it on the result.
- The builder starts from `toBuilder()`, or the source works the property out instead of keeping it in a field.
- The target takes everything in its constructor, which the compiler checks.

## Suppression

```java
// jakiri-ignore[incomplete-mapping]: the internal note must not leave the server
UserDto toDto(User user) { ... }
```

Also supports `// jakiri-ignore-file[incomplete-mapping]: <reason>` and `@SuppressWarnings("jakiri:incomplete-mapping")` with an adjacent `// <reason>` comment.

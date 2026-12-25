# modified-while-iterating

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A loop over a collection that calls a method which adds to the same collection or removes from it. The next step of the loop throws `ConcurrentModificationException`, unless the change happens at the last element but one, when the loop ends early without a word.

Error Prone sees changes in the loop itself. jakiri sees those in the methods that the loop calls.

```text
warning[modified-while-iterating]: this call changes `sessions` while the loop goes over it, and the next step throws `ConcurrentModificationException`
 --> src/main/java/com/example/Sessions.java:44:17
   = evidence: the loop goes over `sessions` (src/main/java/com/example/Sessions.java:42:28)
   = evidence: `Sessions.close` changes it (src/main/java/com/example/Sessions.java:61:9)
   = fix: go over a copy, as in `new ArrayList<>(sessions)`, or collect the changes and make them after the loop
   = legit if: the loop always ends after the change — suppress with `// jakiri-ignore[modified-while-iterating]: <reason>`
```

## Fix

```java
for (var session : new ArrayList<>(sessions)) {
    close(session);
}
```

**Autofix:** `jakiri fix` lets the loop go over a copy.

## When it stays silent

- The loop goes over a copy, or ends right after the call with `break` or `return`.
- The collection is from `java.util.concurrent`, by its type or by what the field holds.

## Suppression

```java
// jakiri-ignore[modified-while-iterating]: close() removes the session only if it is not in the loop
close(session);
```

Also supports `// jakiri-ignore-file[modified-while-iterating]: <reason>` and `@SuppressWarnings("jakiri:modified-while-iterating")` with an adjacent `// <reason>` comment.

# unsubscribed-publisher

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A `Mono`, `Flux`, `Uni` or `Single` that nobody uses. It only describes the work. Nothing happens until something subscribes to it, so the record is never saved and the mail is never sent.

```text
warning[unsubscribed-publisher]: this `Mono` never runs, since nothing subscribes to it
 --> src/main/java/com/example/Orders.java:11:9
   = evidence: a `Mono` only describes the work, and `Store.save` returns one that nobody uses
   = fix: make it a part of the returned `Mono` with `then` or `flatMap`, or call `subscribe()`
   = legit if: the call does its work before it returns — suppress with `// jakiri-ignore[unsubscribed-publisher]: <reason>`
```

## Fix

```java
return orders.save(order).then(log.save(entry));
```

## When it stays silent

- Anything uses the result.

## Suppression

```java
// jakiri-ignore[unsubscribed-publisher]: starts the work itself
store.save(entry);
```

Also supports `// jakiri-ignore-file[unsubscribed-publisher]: <reason>` and `@SuppressWarnings("jakiri:unsubscribed-publisher")` with an adjacent `// <reason>` comment.

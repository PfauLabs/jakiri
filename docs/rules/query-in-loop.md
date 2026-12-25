# query-in-loop

**Profile:** slop · **Severity:** warning · **Category:** Bugs · **Precision:** 0.87 on unseen repositories (54/62, 95% CI [0.77, 0.93])

A loop that sends one query to the database for each element, also known as N+1. With ten rows nobody notices, with ten thousand the page takes minutes.

The query is often several methods away. jakiri looks into the methods that the loop calls, including getters that load something. A lazy JPA relation counts too: `order.getItems()` in a loop over orders sends one query for each order. It reports loops that run for a request or a message.

```text
warning[query-in-loop]: this loop sends one query to the database for each element
 --> src/main/java/com/example/Orders.java:33:23
   = evidence: `Orders.list` calls `UserService.nameOf` (src/main/java/com/example/Orders.java:33:23)
   = evidence: `UserService.nameOf` calls `CrudRepository.findById` (src/main/java/com/example/UserService.java:27:20)
   = fix: load all of them with one query before the loop
   = legit if: there are never more than a few elements — suppress with `// jakiri-ignore[query-in-loop]: <reason>`
```

## Fix

```java
var names = users.findAllById(orders.stream().map(Order::userId).toList()).stream()
        .collect(toMap(User::id, User::name));
for (var order : orders) {
    lines.add(names.get(order.userId()));
}
```

For a lazy relation, fetch it with the entities (`join fetch` or `@EntityGraph`), or put `@BatchSize` on it.

## When it stays silent

- The query changes data. Each change is mostly a statement of its own anyway.
- The query does not depend on the element.
- The collection is written out in the code or made of the values of an enum.
- The loop goes over the parts of the program itself, such as all implementations of an interface.
- The method called has `@Cacheable`.
- The relation is fetched with the entities (`join fetch`, `@EntityGraph`), or has `@BatchSize`.
- The loop runs at the start or by the clock.

## Suppression

```java
// jakiri-ignore[query-in-loop]: an order has at most three addresses
order.addressIds().forEach(id -> addresses.findById(id).ifPresent(result::add));
```

Also supports `// jakiri-ignore-file[query-in-loop]: <reason>` and `@SuppressWarnings("jakiri:query-in-loop")` with an adjacent `// <reason>` comment.

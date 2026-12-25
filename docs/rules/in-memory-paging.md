# in-memory-paging

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A query for one page (`Pageable`) that also fetches a collection. With the collection, one entity takes several rows, so Hibernate cannot limit the rows in the database. It loads all of them, picks the page in memory and only writes a warning to the log. With a large table the server runs out of memory.

```text
warning[in-memory-paging]: `findByName` loads all rows into memory and picks the page there
 --> src/main/java/com/example/Orders.java:12:17
   = evidence: the query fetches `items`, a relation to many (src/main/java/com/example/Order.java:18:24)
   = evidence: one entity then takes several rows, so Hibernate cannot limit them in the database
   = fix: load the ids of the page first, then fetch these with `where id in :ids`; or set `@BatchSize` on `items` and leave the fetch out
   = legit if: the table stays small — suppress with `// jakiri-ignore[in-memory-paging]: <reason>`
```

## Fix

```java
@Query("select o.id from Order o where o.customer.name = :name")
Page<Long> idsByName(String name, Pageable page);

@Query("select o from Order o left join fetch o.items where o.id in :ids")
List<Order> withItems(List<Long> ids);
```

## When it stays silent

- The query only fetches relations to one, such as `order.customer`.
- The query is native SQL.

## Suppression

```java
// jakiri-ignore[in-memory-paging]: there are never more than a hundred
@EntityGraph(attributePaths = "items")
```

Also supports `// jakiri-ignore-file[in-memory-paging]: <reason>` and `@SuppressWarnings("jakiri:in-memory-paging")` with an adjacent `// <reason>` comment.

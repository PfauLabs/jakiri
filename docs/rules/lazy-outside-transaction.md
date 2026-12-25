# lazy-outside-transaction

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A lazy JPA relation that is used where no session is open: in a scheduled task, an `@Async` method or a message listener without `@Transactional`. The session of the repository closes as soon as the query returns, so the relation cannot be loaded anymore.

It works in the controller, because Spring Boot keeps a session open for each request. With `spring.jpa.open-in-view: false` it does not, and jakiri then looks at the handlers too.

```text
warning[lazy-outside-transaction]: `lines` is not loaded and there is no session, so this throws `LazyInitializationException`
 --> src/main/java/com/example/Reminders.java:59:32
   = evidence: `Reminders.remind` starts without a transaction (src/main/java/com/example/Reminders.java:56:5)
   = evidence: the session of `CrudRepository.findAll` is closed when it returns (src/main/java/com/example/Reminders.java:58:28)
   = evidence: the relation is lazy (src/main/java/com/example/Order.java:28:30)
   = fix: load it with the query (`join fetch` or `@EntityGraph`), or put `@Transactional` on the method
   = legit if: a caller opens a transaction in another way — suppress with `// jakiri-ignore[lazy-outside-transaction]: <reason>`
```

## Fix

```java
@Query("select o from Order o join fetch o.lines")
List<Order> findAllWithLines();
```

## When it stays silent

- A method on the way has `@Transactional`.
- The query loads the relation, with `fetch` or `@EntityGraph`.
- The code only asks for the id of the other object, which JPA knows.
- `hibernate.enable_lazy_load_no_trans` is on.

## Suppression

```java
// jakiri-ignore[lazy-outside-transaction]: the caller uses a TransactionTemplate
order.getLines().size();
```

Also supports `// jakiri-ignore-file[lazy-outside-transaction]: <reason>` and `@SuppressWarnings("jakiri:lazy-outside-transaction")` with an adjacent `// <reason>` comment.

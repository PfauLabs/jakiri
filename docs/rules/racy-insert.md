# racy-insert

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A request looks whether a row exists and inserts it if not. Two requests at the same time both hear that there is none. Only a unique key stops the second one, and the table has none. `@Transactional` does not help, since neither sees what the other has not committed yet.

jakiri knows the keys from the `.sql` files in the resources (Flyway and the like) and from the annotations of JPA and MongoDB.

```text
warning[racy-insert]: two requests at once can insert the same `name` twice into `tags`
 --> src/main/java/com/example/Tags.java:18:16
   = evidence: two requests at the same time both hear that there is none, and `CrudRepository.save` runs in each of them (src/main/java/com/example/Tags.java:18:58)
   = evidence: the table `tags` has no unique key for `name`
   = evidence: with two rows, each later `TagRepository.findByName` fails, if it expects one result
   = fix: add a unique key for `name` to the table, and handle `DataIntegrityViolationException`
   = legit if: rows that are there twice do no harm — suppress with `// jakiri-ignore[racy-insert]: <reason>`
```

## Fix

```sql
alter table tags add constraint one_tag unique (name);
```

MongoDB needs `@Indexed(unique = true)` or `@CompoundIndex(unique = true)`, and Spring only makes the index if `spring.data.mongodb.auto-index-creation` is on.

## When it stays silent

- A unique key has these columns, or more than these.
- No script creates the table. If Hibernate makes the tables, only the annotations count.
- The method holds a lock.
- What is saved was loaded before, so it is no new row.
- The code compares the number of rows with a limit other than 0.

## Suppression

```java
// jakiri-ignore[racy-insert]: a nightly job removes what is there twice
if (!tags.existsByName(name)) {
```

Also supports `// jakiri-ignore-file[racy-insert]: <reason>` and `@SuppressWarnings("jakiri:racy-insert")` with an adjacent `// <reason>` comment.

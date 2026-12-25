# load-all

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A request that loads a whole table to keep a few rows, or to count them. The database does both faster, and without moving the table over the network.

```text
warning[load-all]: each request loads the whole table to keep some of its rows
 --> src/main/java/com/example/Users.java:21:16
   = evidence: `CrudRepository.findAll` returns every row (src/main/java/com/example/Users.java:21:16)
   = evidence: `filter` throws them away again (src/main/java/com/example/Users.java:21:16)
   = fix: put the condition into the query
   = legit if: the table always stays small — suppress with `// jakiri-ignore[load-all]: <reason>`
```

## Fix

```java
List<User> findByName(String name);
```

**Autofix:** `jakiri fix` turns `users.findAll().size()` into `(int) users.count()`.

## When it stays silent

- The condition does not depend on anything around it, since it may keep most of the rows.
- The list goes to a variable, where other code may need it.
- The code does not run for a request.

## Suppression

```java
// jakiri-ignore[load-all]: there are eleven categories
categories.findAll().stream().filter(c -> c.id() == id).findFirst();
```

Also supports `// jakiri-ignore-file[load-all]: <reason>` and `@SuppressWarnings("jakiri:load-all")` with an adjacent `// <reason>` comment.

# sql-injection

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Text from a request that becomes a part of an SQL statement. Whoever sends the request can then read or change data that is not theirs.

jakiri follows the text from the handler through the methods of the project to the call that runs the statement. It knows JDBC, Spring JDBC, JPA, Hibernate, jOOQ, JDBI, Vert.x, MyBatis-Plus and PageHelper.

```text
warning[sql-injection]: `search` becomes a part of the SQL statement, so that a caller can change what it does
 --> src/main/java/com/example/UserStore.java:32:16
   = evidence: `search` comes from the request to `UserController.search` (src/main/java/com/example/UserController.java:24:5)
   = evidence: `UserController.search` calls `UserStore.count` (src/main/java/com/example/UserController.java:26:16)
   = fix: pass the value as a parameter (`?` or `:name`); compare names of columns with a fixed list
   = legit if: only people who may do this anyway can get here — suppress with `// jakiri-ignore[sql-injection]: <reason>`
```

## Fix

Values go in as parameters. Names of columns cannot, so compare them with the ones there are:

```java
if (!COLUMNS.contains(search.order())) {
    throw new IllegalArgumentException("unknown column");
}
jdbc.queryForObject("select count(*) from users where name = ? order by " + search.order(), Integer.class, search.name());
```

## When it stays silent

- The code compares the text with a fixed list, matches it against a pattern, or turns it into a number, an enum or a `UUID`.
- A method of the project does that check and throws.
- The text goes in as a parameter of the statement.
- Nothing shows that the text comes from outside, as when a `static` helper takes the name of a table.

## Suppression

```java
// jakiri-ignore[sql-injection]: the form is only there for administrators
jdbc.execute(request.sql());
```

Also supports `// jakiri-ignore-file[sql-injection]: <reason>` and `@SuppressWarnings("jakiri:sql-injection")` with an adjacent `// <reason>` comment.

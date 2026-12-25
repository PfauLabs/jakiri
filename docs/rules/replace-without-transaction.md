# replace-without-transaction

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A method deletes the old rows of a table and then inserts the new ones, and no transaction is open around both. If the insert fails or the program stops in between, the old rows are gone and there are no new ones.

```text
warning[replace-without-transaction]: if the insert fails, the old rows of `tags` are gone and there are no new ones
 --> src/main/java/com/example/Tags.java:17:9
   = evidence: `JdbcTemplate.update` deletes them and commits right away
   = evidence: `JdbcTemplate.update` inserts the new ones after that (src/main/java/com/example/Tags.java:19:13)
   = evidence: neither `Tags.replace` nor what calls it opens a transaction
   = fix: put `@Transactional` on `Tags.replace`
   = legit if: the rows can be made again at any time — suppress with `// jakiri-ignore[replace-without-transaction]: <reason>`
```

## Fix

```java
@Transactional
public void replace(long note, List<String> tags) {
```

**Autofix:** `jakiri fix` adds `@Transactional` to a public method of a Spring bean that other classes call, unless the class is `final`, the method catches exceptions, or it also waits for another server.

## When it stays silent

- The method, one that calls it, or the method of the interface that it implements has `@Transactional`, or the code opens a transaction by hand.
- The table is a cache, an index or the like, which the program can fill again.
- The rows are in MongoDB, where `@Transactional` alone does nothing.

## Suppression

```java
// jakiri-ignore[replace-without-transaction]: the import runs again in a minute
jdbc.update("DELETE FROM rates");
```

Also supports `// jakiri-ignore-file[replace-without-transaction]: <reason>` and `@SuppressWarnings("jakiri:replace-without-transaction")` with an adjacent `// <reason>` comment.

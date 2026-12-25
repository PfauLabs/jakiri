# commit-on-exception

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A `@Transactional` method that writes to the database and then ends with a checked exception. Spring and Jakarta only roll back for a `RuntimeException` or an `Error`. For an `IOException` they commit, and half of the work stays.

```text
warning[commit-on-exception]: if `IOException` ends `Invoices.create`, the transaction still commits what was written before
 --> src/main/java/com/example/Invoices.java:17:13
   = evidence: `Invoices.create` calls `JdbcTemplate.update` (src/main/java/com/example/Invoices.java:16:13)
   = evidence: `Invoices.create` calls `Files.writeString`, which throws `IOException` (src/main/java/com/example/Invoices.java:17:13)
   = evidence: a transaction only rolls back for a `RuntimeException` or an `Error`, unless it says otherwise
   = fix: add `rollbackFor = IOException.class`, or throw an unchecked exception
   = legit if: what was written before has to stay — suppress with `// jakiri-ignore[commit-on-exception]: <reason>`
```

## Fix

```java
@Transactional(rollbackFor = Exception.class)
public void create(String text) throws IOException {
```

**Autofix:** `jakiri fix` adds `rollbackFor = Exception.class` to a plain `@Transactional` on the method.

## When it stays silent

- The annotation says for which exceptions to roll back.
- Nothing is written before the exception, or the method catches it.

## Suppression

```java
// jakiri-ignore[commit-on-exception]: the attempt has to stay on record
@Transactional
```

Also supports `// jakiri-ignore-file[commit-on-exception]: <reason>` and `@SuppressWarnings("jakiri:commit-on-exception")` with an adjacent `// <reason>` comment.

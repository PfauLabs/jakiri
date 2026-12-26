# read-only-write

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A method that changes the database in a transaction marked with `readOnly = true`, mostly because the whole class has the annotation. Hibernate does not write the change and says nothing, and some databases refuse it.

```text
warning[read-only-write]: `Users.rename` changes the database in a read-only transaction
 --> src/main/java/com/example/Users.java:19:13
   = evidence: `Users.rename` calls `JdbcTemplate.update` (src/main/java/com/example/Users.java:19:13)
   = evidence: in a read-only transaction Hibernate does not write changes, and some databases refuse them
   = fix: put `@Transactional` without `readOnly` on the method
   = legit if: the change is meant to be dropped — suppress with `// jakiri-ignore[read-only-write]: <reason>`
```

## Fix

```java
@Transactional
public void rename(long id, String name) {
```

If more than three such methods lead to the same change, jakiri reports it once, where it is made. A method that is there to write then needs a transaction of its own:

```java
@Transactional(propagation = Propagation.REQUIRES_NEW)
public void ensureDefaults(User user) {
```

## When it stays silent

- The method has an annotation of its own without `readOnly`.
- The change happens in a transaction of its own (`REQUIRES_NEW`), in another thread or in a `TransactionTemplate`.

## Suppression

```java
// jakiri-ignore[read-only-write]: a dry run
@Transactional(readOnly = true)
```

Also supports `// jakiri-ignore-file[read-only-write]: <reason>` and `@SuppressWarnings("jakiri:read-only-write")` with an adjacent `// <reason>` comment.

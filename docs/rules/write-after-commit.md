# write-after-commit

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A change of the database in a `@TransactionalEventListener` or in `afterCommit()`. At that point the transaction is over, but Spring still treats it as the current one. JPA joins it and waits for a commit that never comes. The change is lost without an exception, or an update query fails.

```text
warning[write-after-commit]: `Mails.onPaid` changes the database after the commit, and the change is lost
 --> src/main/java/com/example/Mails.java:31:9
   = evidence: `Mails.onPaid` calls `CrudRepository.save` (src/main/java/com/example/Mails.java:31:9)
   = evidence: the transaction is over when `Mails.onPaid` runs, but JPA still joins it, and no commit comes anymore
   = fix: put `@Transactional(propagation = Propagation.REQUIRES_NEW)` on the method that writes
   = legit if: the write does not need a transaction — suppress with `// jakiri-ignore[write-after-commit]: <reason>`
```

## Fix

```java
@TransactionalEventListener
@Transactional(propagation = Propagation.REQUIRES_NEW)
public void onPaid(Paid event) {
```

## When it stays silent

- The call only reads, whatever the name of the listener says. A `@Query` counts by its text, and one with `@Modifying` is always a change.
- The listener runs before the commit.
- A method on the way has a transaction of its own or runs in another thread.
- The change goes through JDBC, MyBatis or MongoDB, which write it anyway.

## Suppression

```java
// jakiri-ignore[write-after-commit]: the log table has no transactions
@TransactionalEventListener
```

Also supports `// jakiri-ignore-file[write-after-commit]: <reason>` and `@SuppressWarnings("jakiri:write-after-commit")` with an adjacent `// <reason>` comment.

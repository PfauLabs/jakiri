# lock-before-commit

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A lock around code that reads the database and then changes it, inside of a transaction. The lock is given back when the block or the method ends, but the transaction only commits after that. In between, the next thread takes the lock, reads the old data and overwrites the change. `@Transactional` on a `synchronized` method has the same problem.

```text
warning[lock-before-commit]: `Stock.take` gives the lock back before its change is committed
 --> src/main/java/com/example/Stock.java:30:13
   = evidence: `Stock.take` calls `JdbcTemplate.update` (src/main/java/com/example/Stock.java:28:13)
   = evidence: the transaction of `Stock.take` (src/main/java/com/example/Stock.java:24:5) only commits when that method has returned
   = evidence: until then the next thread has the lock and still reads the old data
   = fix: take the lock first and start the transaction inside of it, in a method of another bean
   = legit if: the lock protects something else than these rows — suppress with `// jakiri-ignore[lock-before-commit]: <reason>`
```

## Fix

```java
public void take(long id) {
    lock.lock();
    try {
        stock.takeOne(id); // another bean, with @Transactional
    } finally {
        lock.unlock();
    }
}
```

A lock in the database (`select ... for update`) also works, since it lasts until the commit.

## When it stays silent

- The change runs in a transaction of its own (`REQUIRES_NEW`), which commits under the lock.
- The code under the lock does not read the database first, or changes it in one step (`set stock = stock - 1`).
- The code under the lock also changes a field, such as a cache, which the lock is then for.
- No method that leads there has `@Transactional`.

## Suppression

```java
// jakiri-ignore[lock-before-commit]: only keeps two imports from running at once
public synchronized void importAll() {
```

Also supports `// jakiri-ignore-file[lock-before-commit]: <reason>` and `@SuppressWarnings("jakiri:lock-before-commit")` with an adjacent `// <reason>` comment.

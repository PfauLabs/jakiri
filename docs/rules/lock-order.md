# lock-order

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Two locks that the program takes in both orders. If one thread holds the first and waits for the second while another holds the second and waits for the first, both wait forever.

The second lock is mostly taken by a method that is called while the first is held. jakiri follows the calls.

```text
warning[lock-order]: two threads can block each other for good: the locks of `Account` and `Bank` are taken in both orders
 --> src/main/java/com/example/Account.java:21:9
   = evidence: `Account.add` holds `Account` and takes `Bank` through `Bank.changed` (src/main/java/com/example/Account.java:21:9)
   = evidence: `Bank.total` holds `Bank` and takes `Account` through `Account.sum` (src/main/java/com/example/Bank.java:34:20)
   = fix: take the two locks in the same order everywhere, or call the other object after releasing the lock
   = legit if: the two places never run at the same time — suppress with `// jakiri-ignore[lock-order]: <reason>`
```

## Fix

```java
void add(int amount) {
    synchronized (this) {
        sum += amount;
    }
    bank.changed();
}
```

## When it stays silent

- The lock is taken with `tryLock`, which gives up.
- The lock is in a local variable, so that it is not known which one it is.
- Both objects are of the same class.
- Another thread takes the second lock, since the code goes to an executor or into a queue, directly or through a function such as `executor::execute`.

## Suppression

```java
// jakiri-ignore[lock-order]: only the start-up calls this
bank.changed();
```

Also supports `// jakiri-ignore-file[lock-order]: <reason>` and `@SuppressWarnings("jakiri:lock-order")` with an adjacent `// <reason>` comment.

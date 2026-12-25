# rollback-despite-catch

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

An exception that the code catches and goes on, although it has already passed the border of a `@Transactional` method. Spring marks the transaction for a rollback there. The code goes on as if all was well, and the commit at the end throws `UnexpectedRollbackException`: "Transaction silently rolled back because it has been marked as rollback-only".

The `save` and `delete` methods of Spring Data JPA have such a border too.

```text
warning[rollback-despite-catch]: catching `UnknownTag` here does not save the transaction, which fails when it commits
 --> src/main/java/com/example/Tags.java:52:20
   = evidence: `Lookup.find` has `@Transactional`, so the exception marks the transaction for a rollback on its way out
   = evidence: it is the transaction of `Tags.findOrMake` (src/main/java/com/example/Tags.java:49:5)
   = evidence: `Tags.findOrMake` goes on (src/main/java/com/example/Tags.java:53:11), and the commit then throws `UnexpectedRollbackException`
   = fix: check for the case before the call, or give the called method `Propagation.REQUIRES_NEW`
   = legit if: the whole transaction is meant to fail — suppress with `// jakiri-ignore[rollback-despite-catch]: <reason>`
```

## Fix

```java
return tags.findByName(name).orElseGet(() -> tags.save(new Tag(name)));
```

## When it stays silent

- The `catch` block throws an exception itself.
- The called method has a transaction of its own, or names the exception in `noRollbackFor`.
- The called method belongs to the same class, so that Spring sees nothing of the call.

## Suppression

```java
// jakiri-ignore[rollback-despite-catch]: the job is meant to fail as a whole
lookup.find(name);
```

Also supports `// jakiri-ignore-file[rollback-despite-catch]: <reason>` and `@SuppressWarnings("jakiri:rollback-despite-catch")` with an adjacent `// <reason>` comment.

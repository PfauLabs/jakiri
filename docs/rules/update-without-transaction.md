# update-without-transaction

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A call of a `@Modifying` query, or of a method such as `deleteByUser`, that no transaction is open for. Spring Data opens one for `save` and the other methods of its own, but not for those that you declare. The call throws `TransactionRequiredException`.

```text
warning[update-without-transaction]: `Tokens.deleteByUser` needs a transaction, and there is none, so this throws `TransactionRequiredException`
 --> src/main/java/com/example/Sessions.java:21:9
   = evidence: `Account.logout` calls `Sessions.end` (src/main/java/com/example/Account.java:33:9)
   = evidence: nothing between `Account.logout` (src/main/java/com/example/Account.java:31:5) and this call has `@Transactional`
   = evidence: Spring Data only gives `save` and the other methods of its own a transaction
   = fix: put `@Transactional` on `Sessions.end` or on the method of `Tokens`
   = legit if: a caller opens a transaction in another way — suppress with `// jakiri-ignore[update-without-transaction]: <reason>`
```

## Fix

```java
@Transactional
public void end(long user) {
    tokens.deleteByUser(user);
}
```

## When it stays silent

- The method of the repository, or the repository itself, has `@Transactional`.
- Some method on the way from the request or the scheduled task has it.
- The repository does not use JPA.

## Suppression

```java
// jakiri-ignore[update-without-transaction]: the filter opens the transaction
tokens.deleteByUser(user);
```

Also supports `// jakiri-ignore-file[update-without-transaction]: <reason>` and `@SuppressWarnings("jakiri:update-without-transaction")` with an adjacent `// <reason>` comment.

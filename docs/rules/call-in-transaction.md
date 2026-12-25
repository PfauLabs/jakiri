# call-in-transaction

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A transaction that waits for another server. Until the answer comes it keeps a connection of the pool and the rows that it has locked. If the other server is slow, the whole application runs out of connections.

```text
warning[call-in-transaction]: the transaction of `Orders.pay` waits for another server
 --> src/main/java/com/example/Orders.java:18:13
   = evidence: `Orders.pay` calls `Shop.charge` (src/main/java/com/example/Orders.java:18:13)
   = evidence: `Shop.charge` calls `RestTemplate.getForObject` (src/main/java/com/example/Shop.java:36:20)
   = evidence: the connection and the locked rows are taken until the other server answers
   = fix: make the request before the transaction starts or after it has ended
   = legit if: the server is always fast and nothing else waits for the rows — suppress with `// jakiri-ignore[call-in-transaction]: <reason>`
```

## Fix

```java
public void pay(long id) {
    shop.charge(id);
    orders.markAsPaid(id); // the transaction starts here
}
```

## When it stays silent

- The request is more than four calls away.
- A method on the way runs without the transaction, in another thread, or asks for itself whether there is a transaction.

## Suppression

```java
// jakiri-ignore[call-in-transaction]: runs once a night, alone
@Transactional
```

Also supports `// jakiri-ignore-file[call-in-transaction]: <reason>` and `@SuppressWarnings("jakiri:call-in-transaction")` with an adjacent `// <reason>` comment.

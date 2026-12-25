# unheard-event

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

An event that the program publishes and that no `@EventListener` takes. What should happen after it never happens, and there is no error.

```text
warning[unheard-event]: nothing listens to `OrderPaid`, so publishing it does nothing
 --> src/main/java/com/example/Orders.java:31:9
   = evidence: `Orders.pay` publishes it
   = evidence: no `@EventListener` and no `ApplicationListener` takes `OrderPaid` or one of its supertypes
   = fix: write the listener that is missing, or stop publishing the event
   = legit if: a program that uses this one listens — suppress with `// jakiri-ignore[unheard-event]: <reason>`
```

## Fix

```java
@TransactionalEventListener
void on(OrderPaid event) {
```

## When it stays silent

- A listener takes a supertype of the event.
- Others can use the class of the event, since it is a part of a published library.
- The event has `@Externalized`, so it goes to a message broker.

## Suppression

```java
// jakiri-ignore[unheard-event]: the plugins listen to this
publisher.publishEvent(new OrderPaid(id));
```

Also supports `// jakiri-ignore-file[unheard-event]: <reason>` and `@SuppressWarnings("jakiri:unheard-event")` with an adjacent `// <reason>` comment.

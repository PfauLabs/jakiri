# unused-result

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A call of a method that only computes a value, where nothing uses the value. The call does nothing. Most often someone forgot that an object is immutable and wrote `price.plus(tax);` for `price = price.plus(tax);`.

Error Prone knows such methods in the JDK or needs `@CheckReturnValue`. jakiri looks into the methods of the project and those that they call.

```text
warning[unused-result]: the result of `Price.plus` is lost, and the call does nothing else
 --> src/main/java/com/example/Cart.java:27:9
   = evidence: `Price.plus` changes nothing, it only returns a value (src/main/java/com/example/Price.java:8:5)
   = fix: use the result, or remove the call
   = legit if: the call is there for something jakiri does not see, such as loading a class — suppress with `// jakiri-ignore[unused-result]: <reason>`
```

## Fix

```java
price = price.plus(tax);
```

**Autofix:** `jakiri fix` writes `price = price.plus(tax)` if the call is made on a variable of the type that it returns.

## When it stays silent

- The method, or one that it calls, may throw an exception on purpose, change a field, or call a library that jakiri does not know to be harmless.
- The call is in a `try` with a `catch`, so it may be there for the exception.
- The method returns `this`, a parameter or a constant, as a default implementation does.
- A library asks for the method, such as `Iterator.next`.

## Suppression

```java
// jakiri-ignore[unused-result]: warms up the cache of the JIT compiler
price.plus(tax);
```

Also supports `// jakiri-ignore-file[unused-result]: <reason>` and `@SuppressWarnings("jakiri:unused-result")` with an adjacent `// <reason>` comment.

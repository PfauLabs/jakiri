# incomplete-cache-key

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A cache whose key leaves out something that the result depends on. The second caller gets the result of the first, be it the price in another currency or the data of another user. jakiri looks at `@Cacheable` and at `computeIfAbsent` or `get` of maps, Caffeine and Guava.

```text
warning[incomplete-cache-key]: the cache key leaves out `currency`, so another value gets the cached result
 --> src/main/java/com/example/Prices.java:10:23
   = evidence: the key is `#product`
   = evidence: `price` uses `currency` for its result
   = fix: put `#currency` into the key, or leave the key out to use all parameters
   = legit if: the parameter does not change the result — suppress with `// jakiri-ignore[incomplete-cache-key]: <reason>`
```

In a map that the code fills on its own, the function uses a parameter that the key does not have:

```java
return methods.get(MethodKey.from(request), key -> fetchMethods(key, organizer));
```

jakiri reports it only if it finds a caller that passes a value which the key says nothing about, and names that caller.

## Fix

```java
@Cacheable(value = "prices", key = "{#product, #currency}")
```

```java
record Key(MethodKey method, int organizer) {}
```

## When it stays silent

- The method does not use the parameter.
- The annotation mentions it in `condition` or `unless`.
- All callers pass the same value, or a client or service that is a field.
- The value follows from the key, as in `ofAccount(account.getId(), account.getCurrency())`.
- The map is not a field of the class.
- The method compares the parameter with a value first, as in `if (currency.equals("EUR"))`.
- The key is a parameter such as `cacheKey` that the caller has put together.

## Suppression

```java
// jakiri-ignore[incomplete-cache-key]: `client` is only the connection
@Cacheable(value = "prices", key = "#product")
```

Also supports `// jakiri-ignore-file[incomplete-cache-key]: <reason>` and `@SuppressWarnings("jakiri:incomplete-cache-key")` with an adjacent `// <reason>` comment.

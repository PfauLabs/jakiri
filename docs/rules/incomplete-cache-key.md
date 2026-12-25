# incomplete-cache-key

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A `@Cacheable` method whose `key` leaves out a parameter that the result depends on. The second caller gets the result of the first, be it the price in another currency or the data of another user.

```text
warning[incomplete-cache-key]: the cache key leaves out `currency`, so another value gets the cached result
 --> src/main/java/com/example/Prices.java:10:23
   = evidence: the key is `#product`
   = evidence: `price` uses `currency` for its result
   = fix: put `#currency` into the key, or leave the key out to use all parameters
   = legit if: the parameter does not change the result — suppress with `// jakiri-ignore[incomplete-cache-key]: <reason>`
```

## Fix

```java
@Cacheable(value = "prices", key = "{#product, #currency}")
```

## When it stays silent

- The method does not use the parameter.
- The annotation mentions it in `condition` or `unless`.
- The key is a parameter such as `cacheKey` that the caller has put together.

## Suppression

```java
// jakiri-ignore[incomplete-cache-key]: `client` is only the connection
@Cacheable(value = "prices", key = "#product")
```

Also supports `// jakiri-ignore-file[incomplete-cache-key]: <reason>` and `@SuppressWarnings("jakiri:incomplete-cache-key")` with an adjacent `// <reason>` comment.

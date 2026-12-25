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

jakiri follows both to the callers and reports the lookup if the same key can meet different values:

- The key is always the same, and the value comes from a parameter.
- The key and the value are two parameters that come from outside of the program.
- Two callers pass different constants, such as `"EUR"` and `"USD"`.
- The key is an object of your own, made of something that only depends on the value, such as the settings of an account.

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
- All callers pass the same value, or something of a field, such as a client or the settings.
- The value follows from the key, as in `ofAccount(account.getId(), account.getCurrency())`.
- The map is not a field, or it belongs to an object that the program makes somewhere and does not keep.
- The function only makes a new object for the key, such as a counter or a pool, without loading anything.
- The value is a whole object that comes from outside, since it may be a service.
- The method compares the parameter with a value first, as in `if (currency.equals("EUR"))`.
- The key is a parameter such as `cacheKey` that the caller has put together.

## Suppression

```java
// jakiri-ignore[incomplete-cache-key]: `client` is only the connection
@Cacheable(value = "prices", key = "#product")
```

Also supports `// jakiri-ignore-file[incomplete-cache-key]: <reason>` and `@SuppressWarnings("jakiri:incomplete-cache-key")` with an adjacent `// <reason>` comment.

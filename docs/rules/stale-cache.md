# stale-cache

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A `@Cacheable` method whose cache nothing ever empties, while a request changes the data behind it. The cache of Spring has no limit of its own: users keep seeing the old data until the server restarts.

```text
warning[stale-cache]: `countries` keeps the old result until the next restart, although the data changes
 --> src/main/java/com/example/Places.java:32:30
   = evidence: `Places.countries` calls `CrudRepository.findAll` (src/main/java/com/example/Places.java:33:20)
   = evidence: `Places.add` changes the same data (src/main/java/com/example/Places.java:49:13)
   = evidence: nothing has `@CacheEvict("countries")`, and no setting lets the entries run out
   = fix: put `@CacheEvict(cacheNames = "countries", allEntries = true)` on `Places.add`, or let the entries run out after a while
   = legit if: the cache is configured outside of the program — suppress with `// jakiri-ignore[stale-cache]: <reason>`
```

## Fix

```java
@CacheEvict(cacheNames = "countries", allEntries = true)
public void add(Country country) {
```

## When it stays silent

- Something has `@CacheEvict` or `@CachePut` for the cache, or asks the `CacheManager` for it.
- A setting or a call lets entries run out (`expireAfterWrite`, `time-to-live`), or the caches are set up in a file of Ehcache.
- No request changes the data through the same repository.

## Suppression

```java
// jakiri-ignore[stale-cache]: the proxy in front of us sets the limit
@Cacheable("countries")
```

Also supports `// jakiri-ignore-file[stale-cache]: <reason>` and `@SuppressWarnings("jakiri:stale-cache")` with an adjacent `// <reason>` comment.

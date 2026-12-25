# missed-eviction

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A `@CacheEvict` whose key no entry of the cache can have. Spring compares the keys as objects: a list with one element never equals one with three, and a `Long` never equals a `User`. Nothing is removed, and nothing says so. Users see the old data until the entry expires.

```text
warning[missed-eviction]: this never removes anything from `pictures`, so users keep seeing the old data
 --> src/main/java/com/example/Pictures.java:22:17
   = evidence: it removes the entry with the key `{#user}`
   = evidence: `picture` keeps its results under `{#user, #width}` (src/main/java/com/example/Pictures.java:15:19), and no such key is ever equal
   = fix: use the same key in both places, or `allEntries = true`
   = legit if: another program fills the cache — suppress with `// jakiri-ignore[missed-eviction]: <reason>`
```

## Fix

```java
@CacheEvict(value = "pictures", allEntries = true)
public void change(Long user) {
```

## When it stays silent

- One method with `@Cacheable` or `@CachePut` has a key that may be equal.
- A part of a key is not known, such as a property of an object or the result of a call, and could be right.
- The keys are the same as text, such as the number 1 and `"1"`. Redis takes them for one key.
- The program also asks a `CacheManager` for the cache, or uses a `keyGenerator`.

## Suppression

```java
// jakiri-ignore[missed-eviction]: the import fills this cache
@CacheEvict(value = "pictures", key = "#name")
```

Also supports `// jakiri-ignore-file[missed-eviction]: <reason>` and `@SuppressWarnings("jakiri:missed-eviction")` with an adjacent `// <reason>` comment.

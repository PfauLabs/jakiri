# modified-cache

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Code that changes what a `@Cacheable` method returned. A cache in memory keeps the object itself, not a copy. After the change everyone who asks the cache gets the changed one, until the entry runs out.

```text
warning[modified-cache]: `List.add` changes the object in the cache, so everyone gets the changed one
 --> src/main/java/com/example/Menu.java:27:13
   = evidence: the object comes from `Roles.all` (src/main/java/com/example/Menu.java:25:21)
   = evidence: `Roles.all` is cached (src/main/java/com/example/Roles.java:12:9), and a cache in memory hands out the same object each time
   = fix: make a copy and change that one
   = legit if: the cache keeps copies — suppress with `// jakiri-ignore[modified-cache]: <reason>`
```

## Fix

```java
var all = new ArrayList<>(roles.all());
all.add("admin");
```

## When it stays silent

- The program keeps its cache in Redis, Hazelcast or Memcached, which return a copy.
- The method is called on `this`, which goes past the cache.

## Suppression

```java
// jakiri-ignore[modified-cache]: the cache is off in production
roles.all().add("admin");
```

Also supports `// jakiri-ignore-file[modified-cache]: <reason>` and `@SuppressWarnings("jakiri:modified-cache")` with an adjacent `// <reason>` comment.

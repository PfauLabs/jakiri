# growing-collection

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A map or list in an object that lives as long as the program, which requests add to and which nothing ever empties. The memory fills up over days, and the heap dump then shows a map with millions of entries.

```text
warning[growing-collection]: `visits` grows with each request until the memory is full
 --> src/main/java/com/example/Visits.java:17:16
   = evidence: `Visits.visit` adds to it and runs for each request
   = evidence: nothing in the program removes anything from it
   = evidence: `Visits` lives as long as the program
   = fix: remove entries when they are done with, or use a cache with a limit on size or age
   = legit if: there are only a few different entries — suppress with `// jakiri-ignore[growing-collection]: <reason>`
```

## Fix

```java
private final Cache<String, Integer> visits = Caffeine.newBuilder().maximumSize(10_000).build();
```

## When it stays silent

- Something removes entries, asks for the `size()`, or passes the collection on.
- The keys of a map or set do not come from the text of a request. A map by the id of a tenant stays small.

## Suppression

```java
// jakiri-ignore[growing-collection]: there are twelve countries
byCountry.put(request.country(), rate);
```

Also supports `// jakiri-ignore-file[growing-collection]: <reason>` and `@SuppressWarnings("jakiri:growing-collection")` with an adjacent `// <reason>` comment.

# never-equal-comparator

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A comparator that returns 1 or -1 and never 0. For two equal elements it says both that the first is bigger and that the second is. Sorting then throws `IllegalArgumentException: Comparison method violates its general contract!`, but only for some lists of 32 elements or more.

```text
warning[never-equal-comparator]: this comparison never says that two elements are equal
 --> src/main/java/com/example/Items.java:9:20
   = evidence: it returns 1 or -1, and never 0
   = evidence: sorting may throw `IllegalArgumentException: Comparison method violates its general contract!`, and a `TreeMap` does not find its keys
   = fix: return 0 for equal elements, best with `Integer.compare` or `Comparator.comparing`
   = legit if: no two elements are ever equal — suppress with `// jakiri-ignore[never-equal-comparator]: <reason>`
```

## Fix

```java
items.sort(Comparator.comparingInt(Item::price));
```

## When it stays silent

- Some way through the comparator returns 0 or something that is worked out.

## Suppression

```java
// jakiri-ignore[never-equal-comparator]: the ids are unique
items.sort((a, b) -> a.id() > b.id() ? 1 : -1);
```

Also supports `// jakiri-ignore-file[never-equal-comparator]: <reason>` and `@SuppressWarnings("jakiri:never-equal-comparator")` with an adjacent `// <reason>` comment.

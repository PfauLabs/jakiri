# wrong-argument-checked

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A check of one parameter with a message about another one, which nothing checks. It comes from copying the line above and changing only the text.

```text
warning[wrong-argument-checked]: this checks `from`, but its message is about `to`
 --> src/main/java/com/example/Ranges.java:15:9
   = evidence: no `Objects.requireNonNull` of this method gets `to`
   = fix: pass `to`
   = legit if: the message is right as it is — suppress with `// jakiri-ignore[wrong-argument-checked]: <reason>`
```

## Fix

```java
Objects.requireNonNull(from, "from must not be null");
Objects.requireNonNull(to, "to must not be null");
```

**Autofix:** `jakiri fix` passes the parameter that the message names.

## When it stays silent

- The message does not start with the name of a parameter.
- The same method checks the other parameter as well.

## Suppression

```java
// jakiri-ignore[wrong-argument-checked]: `to` follows from `from`
Objects.requireNonNull(from, "to must not be null");
```

Also supports `// jakiri-ignore-file[wrong-argument-checked]: <reason>` and `@SuppressWarnings("jakiri:wrong-argument-checked")` with an adjacent `// <reason>` comment.

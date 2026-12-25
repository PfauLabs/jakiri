# unknown-variable

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A name in an annotation that the method does not have. In `@Cacheable(key = "#userId")` or `@PreAuthorize("#owner == ...")` an unknown name has no value, so the check always fails or the cache throws. A `@PathVariable` that is not in the path makes each request fail. The compiler sees only text in both cases.

```text
warning[unknown-variable]: the path has no `{reviewId}`, so each request to `update` fails
 --> src/main/java/com/example/ReviewController.java:24:19
   = evidence: the path is `/reviews/{reviewid}`, and Spring answers with `MissingPathVariableException`
   = fix: use the name in the path: `reviewid`
   = legit if: something else sets the name — suppress with `// jakiri-ignore[unknown-variable]: <reason>`
```

## Fix

```java
@PutMapping("/reviews/{reviewId}")
public Review update(@PathVariable Long reviewId) {
```

## When it stays silent

- The parameter has a name of its own, as in `@P("owner")`.
- The path variable is optional, or its name or a part of the path comes from a constant.
- The class has a superclass or an interface in the program, which may have the rest of the path.

## Suppression

```java
// jakiri-ignore[unknown-variable]: a filter adds the variable
public Review update(@PathVariable Long reviewId) {
```

Also supports `// jakiri-ignore-file[unknown-variable]: <reason>` and `@SuppressWarnings("jakiri:unknown-variable")` with an adjacent `// <reason>` comment.

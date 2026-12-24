# semantic-clone

**Profile:** slop · **Severity:** error · **Category:** Duplication · **Precision:** 0.98 (96/98, 95% CI [0.93, 0.99])

Live production methods with identical signatures and normalized AST bodies once parameters and locals are renamed and every non-local call, field, and type resolves to the same declaration. Calls of helpers that are copies themselves count as the same call, and so do constants with the same name and value. Copies that were changed afterwards are for [`repeated-logic`](repeated-logic.md). Keeps the canonical copy (preferring published API, wider visibility, then first location) and reports duplicates.

```text
error[semantic-clone]: `com.example.CartHelper.showTotal` repeats the logic of `com.example.PriceFormatter.formatPrice` in src/main/java/com/example/PriceFormatter.java
 --> src/main/java/com/example/CartHelper.java:8:19
  |
 8 |     static String showTotal(int cents, String unit) {
  |                   ^^^^^^^^^
  = evidence: with locals renamed, the parameters and body match `com.example.PriceFormatter.formatPrice` at src/main/java/com/example/PriceFormatter.java:5:19 (4 statements)
  = evidence: both resolve every non-local call, field, and type to the same declarations
  = fix: call `com.example.PriceFormatter.formatPrice` instead and remove `showTotal`
  = legit if: the two copies are meant to evolve independently — suppress with `// jakiri-ignore[semantic-clone]: <reason>`
```

## Fix

Call the canonical method directly and delete the duplicate, or extract a shared helper.

## When it stays silent

- Identical source text whose calls, fields, or types resolve to different declarations.
- Small bodies: about three trivial statements, or one or two with fewer than 16 expressions.
- `synchronized` methods next to plain ones.
- Constructors, `main` methods, record accessors, test methods, and standard boilerplate (`equals`, `hashCode`, `toString`, `compareTo`).
- Bodies differing in operators, literals, or cast/`instanceof` target types.

## Suppression

```java
// jakiri-ignore[semantic-clone]: intentionally decoupled billing copy
static String showTotal(int cents, String unit) { ... }
```

Also supports `// jakiri-ignore-file[semantic-clone]: <reason>` and `@SuppressWarnings("jakiri:semantic-clone")` with an adjacent `// <reason>` comment.

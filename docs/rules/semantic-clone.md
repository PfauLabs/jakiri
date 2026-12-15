# semantic-clone

**Profile:** slop · **Severity:** error · **Category:** Duplication · **Precision:** 0.95 (42 TP / 2 FP, 95% CI [0.85, 0.99] across 7 corpus repos)

Methods whose bodies match once local names are renamed and symbols resolve to the same declarations.

Flags live production methods whose parameter types, return type, and normalized body AST are identical to another method in the build after alpha-renaming parameters and local variables, and where every non-local call, field, and type resolves to the same semantic symbol. The rule keeps the canonical copy (preferring published API, then wider visibility, then first source location) and reports the duplicates.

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

## When it stays silent

- Identical text that resolves calls, fields, or types to different declarations.
- Small methods (fewer than 20 AST nodes or fewer than 3 statements) that can match by coincidence.
- Standard boilerplate methods (`equals`, `hashCode`, `toString`, `compareTo`), constructors, record accessors, and test methods.
- Methods differing in operators (e.g. unary `+` vs `-`), literals, or target types in casts/`instanceof`.

## When the finding is wrong

```java
// jakiri-ignore[semantic-clone]: intentionally decoupled billing copy
static String showTotal(int cents, String unit) { ... }
```

Use `// jakiri-ignore-file[semantic-clone]: <reason>` to suppress the rule for an entire file.

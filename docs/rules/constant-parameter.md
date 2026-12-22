# constant-parameter

**Profile:** slop · **Severity:** warning · **Category:** Overwide interfaces · **Precision:** 1.00 on the corpus (37/37, 95% CI [0.91, 1.00]), 0.94 on unseen repositories (16/17, 95% CI [0.73, 0.99])

A parameter that has the same constant value at every call in the build, tests included, while the method branches on it. One side of the branch never runs: a flag nobody turns on, a value nobody passes. It is the counterpart of [`overwide-contract`](overwide-contract.md), which finds the parameter that is never `null`.

```text
warning[constant-parameter]: parameter `bold` of `com.example.Render.text` is `false` at every call
 --> src/main/java/com/example/Render.java:4:34
  |
4 |     static String text(String s, boolean bold) { return bold ? "<b>" + s + "</b>" : s; }
  |                                  ^^^^^^^^^^^^
   = evidence: checked 2 production and 0 test call site(s), all pass `false`: src/main/java/com/example/Main.java:5:9, src/main/java/com/example/Main.java:6:9
   = evidence: `text` branches on it at src/main/java/com/example/Render.java:4:57, so the other side never runs
   = fix: remove `bold` and the branch for any other value, or pass the value that branch was written for
   = legit if: a caller outside this build passes another value — suppress with `// jakiri-ignore[constant-parameter]: <reason>`
```

## Fix

Remove the parameter and the branch that never runs, or pass the value the branch was written for.

## When it stays silent

- Calls pass different values, or one passes anything but a constant. Constants are `true`, `false`, `null`, `""`, an empty collection or `Optional`, and enum constants; numbers and other texts are tuning values.
- A test passes another value: the parameter is a test seam.
- Nothing branches on the parameter alone, or the branch cannot tell the constant apart. `flag ? 1 : 0` with two literals is a conversion, not a branch.
- The method reassigns the parameter.
- Overriding and overridden methods, methods used as a reference (`Render::text`), varargs, published API, and methods a framework calls, whether the annotation is on the method (`@Bean`), on a parameter (`@RequestParam`, `@Observes`) or the class is a GraphQL resolver.
- Constructors of records that a deserializer or configuration binder creates.

A parameter that only passes on another constant parameter is constant too.

## Suppression

```java
// jakiri-ignore[constant-parameter]: the plugin host passes true through reflection
static String text(String s, boolean bold) { ... }
```

Also supports `// jakiri-ignore-file[constant-parameter]: <reason>` and `@SuppressWarnings("jakiri:constant-parameter")` with an adjacent `// <reason>` comment.

# unread-property

**Profile:** slop · **Severity:** warning · **Category:** State · **Precision:** 0.91 on the corpus (41/45, 95% CI [0.79, 0.96]), 0.83 on unseen repositories (50/60, 95% CI [0.72, 0.91])

A record component, or a field with a Lombok getter, that production code fills in and never reads: the value is computed, passed along and lost. Often it is information somebody meant to show or act on. [`unwired-code`](unwired-code.md) keeps the components of a live record alive, and [`write-only-state`](write-only-state.md) takes the generated getter for a read.

```text
warning[unread-property]: production code fills in `Report.skipped` but never reads it
 --> src/main/java/com/example/Report.java:5:39
  |
5 | record Report(int files, List<String> skipped) {}
  |                                       ^^^^^^^
   = evidence: `Report` is built or set at src/main/java/com/example/Scanner.java:12:16
   = evidence: nothing reads `Report.skipped`, tests included
   = evidence: production code does not print, serialize, compare or hash values of `Report`
   = fix: read `skipped` where it was meant to matter, or remove it and the code that computes it
   = legit if: something jakiri cannot see reads it (reflection, a template, another build) — suppress with `// jakiri-ignore[unread-property]: <reason>`
```

## Fix

Read the value where it was meant to matter, or remove it together with the code that computes it.

## When it stays silent

- Reachable production code reads it through the accessor, the field, a method reference or a record pattern.
- A value of the type is used as a whole: concatenated or printed, compared, put into a `Set` or used as a `Map` key, or handed to code that takes an `Object` or any `T` (a logger, a serializer, a template model). That includes what a handler returns as `List<?>` or `Map<String, ?>`. The same goes for types that hold it, and for exceptions with a `toString` of their own, which whoever logs them prints.
- A framework, serializer, ORM or configuration binder creates or reads the type.
- The accessor implements an interface method, the type is published API, or the project exists for tests.
- Plain classes with written getters, which `unwired-code` and `write-only-state` cover, and configuration classes, which [`inert-config-field`](inert-config-field.md) covers.

Reads that only tests or dead code make do not count; the evidence says so. Templates that read a property by name (`${report.skipped}`) are not searched, but a value that reaches a template model as an `Object` counts as used.

## Suppression

```java
// jakiri-ignore[unread-property]: read by the mail template
record MailModel(String subject) {}
```

Also supports `// jakiri-ignore-file[unread-property]: <reason>` and `@SuppressWarnings("jakiri:unread-property")` with an adjacent `// <reason>` comment.

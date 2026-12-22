# never-assigned-field

**Profile:** experimental · **Severity:** warning · **Category:** State

A field that production code reads while nothing in the build assigns it anything but `null`. Every read sees the default, and the code that depends on another value cannot run. It is the mirror image of [`write-only-state`](write-only-state.md).

```text
warning[never-assigned-field]: field `com.example.Client.session` is read but never assigned, so it is always `null`
 --> src/main/java/com/example/Client.java:6:21
  |
6 |     private Session session;
  |                     ^^^^^^^
   = evidence: 2 production read(s): src/main/java/com/example/Client.java:19:13, src/main/java/com/example/Client.java:20:13
   = evidence: nothing in the build assigns it, tests included
   = fix: assign `session` where its value was meant to come from, or remove it with the code that depends on it
   = legit if: something jakiri cannot see assigns it (reflection, a serializer, injection) — suppress with `// jakiri-ignore[never-assigned-field]: <reason>`
```

## Fix

Assign the field where its value was meant to come from. A common cause is a local variable of the same name that takes the value instead. Otherwise remove the field and the code that depends on it.

## When it stays silent

- Anything assigns it another value, tests, constructors and reflective handles (`getDeclaredField("session")`, `VarHandle`) included, or its declaration does.
- It is `final`, or carries an annotation other than a nullness one: injection, configuration and mapping fill such fields.
- A deserializer, an ORM, a configuration binder or native code may fill the class, or nothing in the build creates it.
- The class is published API, whose subclasses may be elsewhere.

## Suppression

```java
// jakiri-ignore[never-assigned-field]: filled in by the test container through reflection
private Session session;
```

Also supports `// jakiri-ignore-file[never-assigned-field]: <reason>` and `@SuppressWarnings("jakiri:never-assigned-field")` with an adjacent `// <reason>` comment.

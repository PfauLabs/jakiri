# repeated-logic

**Profile:** experimental · **Severity:** warning · **Category:** Duplication

Code that was copied and then changed. A bug fixed in one copy stays in the others, and a reader has to compare them line by line to learn what differs. Exact copies of whole methods are for [`semantic-clone`](semantic-clone.md).

It finds three things:

- **Methods that are the same but for a few places**: a literal, a field, an operator, a type, the method that is called, or a step that only one of them has. The finding names each difference and what the shared method would take for it. Three or more look-alikes are one finding.
- **Code that writes out what a method already does.** The finding shows the call that can replace it.
- **Statements that methods share** when the rest of the methods differs, if a method of their own could hold them.

```text
warning[repeated-logic]: `com.example.Durations.minutes`, `com.example.Durations.hours` are the same code but for 2 places
  --> src/main/java/com/example/Durations.java:12:17
   |
12 |     static long minutes(String text) {
   |                 ^^^^^^^
   = evidence: 24 expressions are the same in all of them
   = evidence: src/main/java/com/example/Durations.java:21:17: `com.example.Durations.hours` has `'h'` for `'m'`, `3600L` for `60L`
   = fix: write the code once, as a method in `Durations` with a parameter of type `char` for `'m'` / `'h'`, a parameter of type `long` for `60L` / `3600L`, and call it from each
   = legit if: the code is alike by chance and each copy will change for reasons of its own — suppress with `// jakiri-ignore[repeated-logic]: <reason>`
```

Code is compared with every call, field and type resolved, so equal text that calls different methods is different code. Names of locals, parentheses, `this.` and the braces of single statements do not matter.

## Fix

- For methods that differ in a few places, write one method that takes what differs. If they differ in members that each class has for itself, put the method in a common superclass with an abstract method for those.
- For code that repeats a method, call the method.
- For shared statements, move them into a method in the place that the fix names, which is the closest one that all can use.

## When it stays silent

- Sharing costs more than it saves. Each difference has a price: a value the least, a function more, and a step that only one copy has the most. So the same steps on two entity classes, where every getter and setter differs, need a lot of common code to be reported.
- The shared method would need more than seven parameters, or would have to work with two primitive types.
- The statements would give back more than one value, return from the method around them, or jump out of a loop.
- The code runs in another order in the copies.
- One copy is `synchronized` and the other is not, one is deprecated, or they are versions of one API (`v1.Parser.parse` and `v2.Parser.parse`).
- Short implementations of the same library method, which are alike because the library asks for it.
- No module exists that all the copies can use.
- Constructors, tests, generated code and unreachable code.

## Suppression

Put the comment at the method that the finding points to.

```java
// jakiri-ignore[repeated-logic]: the two formats will drift apart
static long minutes(String text) { ... }
```

Also supports `// jakiri-ignore-file[repeated-logic]: <reason>` and `@SuppressWarnings("jakiri:repeated-logic")` with an adjacent `// <reason>` comment.

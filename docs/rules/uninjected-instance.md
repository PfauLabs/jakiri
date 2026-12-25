# uninjected-instance

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

An object made with `new` although its class has `@Autowired`, `@Inject` or `@Value` fields. The framework only fills the objects that it makes itself, so the fields are null.

```text
warning[uninjected-instance]: this `Report` has no `mailer`, since the framework only fills the objects that it makes
 --> src/main/java/com/example/Jobs.java:33:9
   = evidence: nothing but the framework sets `mailer` (src/main/java/com/example/Report.java:16:24)
   = fix: take the object from the framework: inject it, or pass what it needs to its constructor
   = legit if: the object is only used for methods that need no other bean — suppress with `// jakiri-ignore[uninjected-instance]: <reason>`
```

## Fix

Let the framework pass the object in, or give the class a constructor that takes what it needs.

## When it stays silent

- A `@Bean` method returns the object, since Spring fills its fields then.
- The object goes to `autowireBean` or the like.
- The code sets the field itself.

## Suppression

```java
// jakiri-ignore[uninjected-instance]: only its static texts are used
new Report().header();
```

Also supports `// jakiri-ignore-file[uninjected-instance]: <reason>` and `@SuppressWarnings("jakiri:uninjected-instance")` with an adjacent `// <reason>` comment.

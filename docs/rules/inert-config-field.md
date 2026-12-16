# inert-config-field

**Profile:** experimental · **Severity:** error · **Category:** Dead & hollow layers

Field or record component on a configuration type (`@ConfigurationProperties`, `@ConfigMapping`, `@ConfigProperties`, or `@Value`-bearing class) with zero direct reads and zero calls to its getter/accessor across the build.

```text
error[inert-config-field]: config field `com.example.AppProperties.maxRetries` is populated but never read
 --> src/main/java/com/example/AppProperties.java:8:17
  |
8 |     private int maxRetries = 3;
  |                 ^^^^^^^^^^
  = evidence: declared on config type `com.example.AppProperties` with 0 reads (and 0 calls to its getter) across the build
  = fix: wire `maxRetries` into the behavior it configures, or remove the dead setting
  = legit if: bound for external configuration validation or documentation — suppress with `// jakiri-ignore[inert-config-field]: <reason>`
```

## Fix

Wire the setting into the behavior it configures, or delete the unused field.

## When it stays silent

- Fields read directly anywhere in the build or via a called JavaBean/record/Lombok accessor (`getX()`, `isX()`, `x()`), including through super-interfaces.
- Properties referenced by framework annotations (`@ConditionalOnProperty` including split `prefix`/`name`, `@Requires`, `@Value`, `@Property`, `@ConfigProperty`, `@Scheduled`).
- Published library APIs, `static` constants, and generated code.

## Suppression

```java
// jakiri-ignore[inert-config-field]: kept so old config files remain schema-valid during migration
private int legacyTimeoutSeconds;
```

Also supports `// jakiri-ignore-file[inert-config-field]: <reason>` and `@SuppressWarnings("jakiri:inert-config-field")` with an adjacent `// <reason>` comment.

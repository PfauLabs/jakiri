# inert-config-field

**Profile:** experimental · **Severity:** error · **Category:** Dead & hollow layers

Configuration class field that is populated but never read.

Agents often add configuration knobs to `@ConfigurationProperties`, `@ConfigMapping`, `@ConfigProperties`, or `@Value`-injected fields and forget to wire them into runtime logic. `inert-config-field` checks both direct field reads and calls to JavaBean/record/Lombok accessors (`getX()`, `isX()`, `x()`).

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

## When it stays silent

- Fields read directly anywhere in the build, accessed via a called getter/record accessor (including transitive super-interfaces), or referenced by framework property bindings (`@ConditionalOnProperty` including split `prefix`/`name`, `@Requires`, `@Value`, `@Property`, `@ConfigProperty`, `@Scheduled`).
- Published library APIs, `static` constants, and generated code.

## When the finding is wrong

```java
// jakiri-ignore[inert-config-field]: kept so old config files remain schema-valid during migration
private int legacyTimeoutSeconds;
```

Use `// jakiri-ignore-file[inert-config-field]: <reason>` to suppress the rule for an entire file.

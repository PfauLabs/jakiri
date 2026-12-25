# unknown-config-key

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A key in `application.yml` or `application.properties` that stands below the prefix of one of your `@ConfigurationProperties` classes, although the class has no such property. Spring Boot says nothing about it, and the default stays. It is a typo, a block at the wrong depth, or a setting whose property was renamed.

```text
warning[unknown-config-key]: nothing reads `gateway.default-max-concurrent`, so this setting has no effect
 --> src/main/resources/application.yml:65:3
   = evidence: `GatewayProperties` takes the settings here and has no such property (src/main/java/com/example/GatewayProperties.java:17:14)
   = evidence: Spring Boot says nothing about a key that it does not know
   = fix: write `default-max-concurrent-requests`
   = legit if: another program reads the key — suppress with `# jakiri-ignore[unknown-config-key]: <reason>`
```

## Fix

Write the key as the class has it. To hear about the next one at startup, let the class refuse unknown keys:

```java
@ConfigurationProperties(prefix = "gateway", ignoreUnknownFields = false)
```

## When it stays silent

- The key is one of Spring Boot itself (`spring`, `server`, `management`, `logging`), even if a class of yours reads some of them.
- No class of the program takes the prefix, as with `spring` or `server`.
- The code mentions the whole key, as in `@Value("${gateway.name}")`.
- The key belongs to a map, a list or a class of a library.

## Suppression

A comment on the same line or on the one before it, for the key and everything below it:

```yaml
# jakiri-ignore[unknown-config-key]: read by the agent next to us
agent:
  port: 9100
```

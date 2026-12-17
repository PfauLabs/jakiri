# lombok-logger

**Profile:** lombok · **Severity:** warning · **Category:** Lombok

Hand-written `private static final` logger fields initialized directly for the enclosing class (SLF4J, Log4j2, JUL, Commons Logging, or JBoss Logging) in Lombok-enabled modules.

```text
warning[lombok-logger]: hand-written logger field `com.example.OrderService.log` can be replaced with Lombok `@Slf4j`
 --> src/main/java/com/example/OrderService.java:6:33
  |
6 |     private static final Logger log = LoggerFactory.getLogger(OrderService.class);
  |                                 ^^^
  = evidence: standard `private static final` logger initialized for enclosing class `OrderService`
  = evidence: Lombok is present on this unit's annotation processor path
  = fix: annotate `OrderService` with `@Slf4j` and delete field `log`
  = legit if: the logger uses a custom topic/visibility or a non-standard field name required by tooling — suppress with `// jakiri-ignore[lombok-logger]: <reason>`
```

## Fix

Annotate the class with the matching Lombok logger annotation (`@Slf4j`, `@Log4j2`, `@Log`, `@CommonsLog`, or `@JBossLog`) and remove the hand-written field.

## When it stays silent

- Modules without Lombok on the annotation processor path.
- Classes already annotated with a Lombok logger annotation (`@Slf4j`, `@Log4j2`, `@Log`, `@CommonsLog`, `@JBossLog`, `@CustomLog`).
- Loggers initialized with a custom string topic name or a different class literal.

## Suppression

```java
// jakiri-ignore[lombok-logger]: field name LOGGER required by logging audit tool
private static final Logger LOGGER = LoggerFactory.getLogger(OrderService.class);
```

Also supports `// jakiri-ignore-file[lombok-logger]: <reason>` and `@SuppressWarnings("jakiri:lombok-logger")` with an adjacent `// <reason>` comment.

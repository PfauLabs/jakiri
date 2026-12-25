# log-placeholders

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A log message with more or fewer `{}` than values. The log then shows `{}` where the value should be, or drops a value without a word. It mostly shows when someone needs the log. Covers SLF4J and Log4j 2.

```text
warning[log-placeholders]: the log will not show all the values that it gets
 --> src/main/java/com/example/LagEstimator.java:97:7
   = evidence: the message has 4 `{}` and gets 5 values
   = fix: add a `{}` for each value
   = legit if: the braces are part of the text — suppress with `// jakiri-ignore[log-placeholders]: <reason>`
```

## Fix

Here the message was `"... (lag={}, velocity={:.2f})"`. SLF4J knows only `{}`:

```java
log.debug("{}:{} (lag={}, velocity={})", group, topic, lag, String.format("%.2f", velocity));
```

**Autofix:** `jakiri fix` turns `{:.2f}` or `%s` into `{}`, or adds the missing `{}` at the end of the message. It does not touch messages with too many.

## When it stays silent

- The last value is an exception, which needs no `{}`.
- The message or the array of values is put together elsewhere.
- A value is a `StructuredArgument` of the Logstash encoder.

## Suppression

```java
// jakiri-ignore[log-placeholders]: prints a template
log.info("use {} for a value");
```

Also supports `// jakiri-ignore-file[log-placeholders]: <reason>` and `@SuppressWarnings("jakiri:log-placeholders")` with an adjacent `// <reason>` comment.

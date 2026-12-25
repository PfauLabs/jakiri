# untrusted-format

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Text from a request or from the chat of a game that ends up in a format string. A user who writes `100%` makes the call throw, and `%1$999999999s` makes it fill the memory.

```text
warning[untrusted-format]: a `%` in what someone else wrote breaks this call, since it is a part of the format string
 --> src/main/java/com/example/Chat.java:21:9
   = evidence: `text` contains the message of the player
   = evidence: `AsyncPlayerChatEvent.setFormat` reads it as a format string, so `100%` throws
   = fix: pass the text as a value for a `%s`, or double each `%` in it
   = legit if: something has doubled each `%` before — suppress with `// jakiri-ignore[untrusted-format]: <reason>`
```

It follows the text of a request through your own methods, such as `log(String message, Object... values)`. A chat message of Bukkit and the result of `URLEncoder`, which writes `%C3%A9` for an accent, are only followed within one method. The calls that read a format string are `String.format`, `formatted`, `printf`, `Formatter`, and `setFormat` of the chat events of Bukkit.

## Fix

```java
String.format("Hello %s, it is %s", name, time);
event.setFormat("[game] %s: %s");
```

## When it stays silent

- The text went through a `replace` that doubles each `%` or takes it out, here, in a method that this one calls, or in all callers.
- The value is a number.

## Suppression

```java
// jakiri-ignore[untrusted-format]: `texts.get` escapes its values
event.setFormat(texts.get("chat", event.getMessage()));
```

Also supports `// jakiri-ignore-file[untrusted-format]: <reason>` and `@SuppressWarnings("jakiri:untrusted-format")` with an adjacent `// <reason>` comment.

# command-injection

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Text from a request that becomes a part of a shell command, a script or an expression, so that whoever sends it can run code on the server.

```text
warning[command-injection]: `host` becomes a part of the code that runs here
 --> src/main/java/com/example/Ping.java:12:9
   = evidence: `host` comes from the request to `Ping.run` (src/main/java/com/example/Ping.java:10:5)
   = fix: start the program without a shell and pass each argument on its own; compare the program with a fixed list
   = legit if: only people who may do this anyway can get here — suppress with `// jakiri-ignore[command-injection]: <reason>`
```

## Fix

```java
new ProcessBuilder("ping", "-c", "1", host).start();
```

## When it stays silent

- The code compares the text with a fixed list, matches it against a pattern, or turns it into a number, an enum or a `UUID`.
- A method of the project does that check and throws.
- The text is one argument of a fixed program, and that program is no shell.

## Suppression

```java
// jakiri-ignore[command-injection]: the console is only there for administrators
Runtime.getRuntime().exec(request.command());
```

Also supports `// jakiri-ignore-file[command-injection]: <reason>` and `@SuppressWarnings("jakiri:command-injection")` with an adjacent `// <reason>` comment.

# unclosed-resource

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A file, connection or thread pool that nothing closes, or that stays open when a call before the `close()` throws. Open files and connections run out sooner or later, and the threads of a forgotten pool keep running.

jakiri follows the object through the methods of the project: one that opens and returns it, one that closes what it is given, a wrapper such as `BufferedReader`.

```text
warning[unclosed-resource]: nothing closes this `InputStream`
 --> src/main/java/com/example/Settings.java:23:25
   = evidence: `Files2.open` opens it and returns it (src/main/java/com/example/Files2.java:12:5)
   = evidence: it stays open until the garbage collector happens to find it
   = fix: open it in a `try (...)` statement
   = legit if: it has to stay open as long as the program runs — suppress with `// jakiri-ignore[unclosed-resource]: <reason>`
```

## Fix

```java
try (var in = Files2.open(path)) {
    settings.load(in);
}
```

**Autofix:** `jakiri fix` puts a variable with a file or stream into `try (...)`, up to the end of its block. Thread pools stay as they are.

## When it stays silent

- The object goes to a field, a collection, a function or a library other than the JDK, which may close it later.
- `main` opens it, since the end of the program closes everything.
- A `Statement` goes with its connection: the method opens and closes that itself, or a library such as `JdbcTemplate` passes it to a function.
- Closing it does nothing, as for `StringReader` or `ByteArrayInputStream`.

## Suppression

```java
// jakiri-ignore[unclosed-resource]: the pool lives as long as the server
var pool = Executors.newFixedThreadPool(4);
```

Also supports `// jakiri-ignore-file[unclosed-resource]: <reason>` and `@SuppressWarnings("jakiri:unclosed-resource")` with an adjacent `// <reason>` comment.

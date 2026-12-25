# stuck-process

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

An external program that is waited for in the wrong order. The system keeps only a few kilobytes of output for it. If the code waits for the end first and reads afterwards, the program stops at the point where the buffer is full, and both wait for each other. If the code reads everything first and only then waits with a timeout, the timeout comes too late: a program that hangs never closes its output.

```text
warning[stuck-process]: this timeout never fires, since the output is read to its end before it starts
 --> src/main/java/com/example/Converter.java:19:14
   = evidence: `InputStream.readAllBytes` returns only when the program ends (src/main/java/com/example/Converter.java:18:33)
   = evidence: a program that hangs keeps the thread in there, and `waitFor` is never reached
   = fix: read the output in another thread, or send it to a file with `redirectOutput`, and wait here
   = legit if: the program always ends by itself — suppress with `// jakiri-ignore[stuck-process]: <reason>`
```

## Fix

```java
var log = Files.createTempFile("convert", ".log");
var process = new ProcessBuilder("convert", file)
        .redirectErrorStream(true)
        .redirectOutput(log.toFile())
        .start();
if (!process.waitFor(30, TimeUnit.SECONDS)) {
    process.destroyForcibly();
}
```

## When it stays silent

- The output goes to a file or to the console of the program itself.
- Another thread reads it.
- The program is only asked for its version or its path, which always fits into the buffer.
- The code reads everything and then waits without a timeout.
- The code reads and waits in turns, or only reads what is `ready()`.

## Suppression

```java
// jakiri-ignore[stuck-process]: prints a single line
process.waitFor();
```

Also supports `// jakiri-ignore-file[stuck-process]: <reason>` and `@SuppressWarnings("jakiri:stuck-process")` with an adjacent `// <reason>` comment.

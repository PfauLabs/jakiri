# wrong-delegate

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A method of a wrapper that calls another method of the wrapped object than its name says, while the other methods of the class all call their namesake. It is the typical slip when twenty such methods are written by copying.

```text
warning[wrong-delegate]: `isShuttingDown` calls `executor.isShutdown`, but `executor` also has `isShuttingDown`
 --> src/main/java/com/example/SerialExecutor.java:303:20
   = evidence: 6 other methods of this class call the method of `executor` with their own name
   = evidence: `Executor.isShuttingDown` takes the same parameters
   = fix: call `executor.isShuttingDown`
   = legit if: the other method is meant — suppress with `// jakiri-ignore[wrong-delegate]: <reason>`
```

## Fix

```java
@Override
public boolean isShuttingDown() {
    return executor.isShuttingDown();
}
```

**Autofix:** `jakiri fix` calls the method with the name of the wrapper's.

## When it stays silent

- Fewer than three methods of the class forward to the field, or more than a quarter of them use other names.
- The names mean the same, as `getSize` and `size` do, or one of the methods is deprecated.
- The method does anything besides the one call.

## Suppression

```java
// jakiri-ignore[wrong-delegate]: a stopped pool still finishes its tasks
return executor.isShutdown();
```

Also supports `// jakiri-ignore-file[wrong-delegate]: <reason>` and `@SuppressWarnings("jakiri:wrong-delegate")` with an adjacent `// <reason>` comment.

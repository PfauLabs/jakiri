# injected-methods

**Profile:** experimental · **Severity:** warning · **Category:** Hollow layers

Constructor injecting multiple methods of the same collaborator as separate function-typed parameters (`Supplier`, `Function`, `Consumer`, `Runnable`, etc.) instead of taking the collaborator directly.

```text
warning[injected-methods]: constructor `Shipper` injects 2 methods of `demo.Main.CoreLink` as separate function parameters (`ready`, `send`)
 --> src/main/java/demo/Main.java:18:9
  |
18 |         Shipper(BooleanSupplier ready, Function<Batch, CompletableFuture<Boolean>> send) {
  |         ^^^^^^^
  = evidence: parameters `ready`, `send` receive methods of the same `demo.Main.CoreLink` instance at all 1 production call site
  = evidence: bound methods: `ready`, `send`
  = fix: inject `CoreLink` directly into `Shipper` instead of passing `ready`, `send` as separate function parameters
  = legit if: these function parameters represent independent behaviors that vary across callers — suppress with `// jakiri-ignore[injected-methods]: <reason>`
```

## Fix

Accept the collaborator (or a narrow interface when crossing module boundaries) in the constructor and call its methods directly instead of threading individual bound method references or forwarding lambdas through every call site.

## When it stays silent

- Single function-typed constructor parameter (single callbacks, lazy factories, retry/circuit-breaker actions, or cycle-breaking `Supplier<T>`).
- Parameters receiving methods of **different** instances (e.g. `new Diff(left::size, right::size)`).
- Parameters whose call sites pass distinct behaviors, custom lambdas, or curried/adapted arguments (e.g. `() -> link.send(DEFAULT_BATCH)`).
- Static method references (e.g. `System::currentTimeMillis`, `System::nanoTime`) and unbound instance references (e.g. `String::isEmpty`).
- Records, enums, abstract classes, constructors referenced via `Foo::new`, and classes instantiated only from tests or DI/reflection (0 production `new` sites).
- Public constructors of a published module, or of one that a published module exposes.
- Collaborators in another Gradle module not visible to the constructor's unit receive a cross-module fix suggesting a narrow interface instead of direct injection.

## Suppression

```java
// jakiri-ignore[injected-methods]: plugin callback seam decoupled from host API
Shipper(BooleanSupplier ready, Function<Batch, CompletableFuture<Boolean>> send) { ... }
```

Also supports `// jakiri-ignore-file[injected-methods]: <reason>` and `@SuppressWarnings("jakiri:injected-methods")` with an adjacent `// <reason>` comment.

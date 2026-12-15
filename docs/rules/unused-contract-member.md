# unused-contract-member

**Profile:** experimental · **Severity:** warning · **Category:** Overwide interfaces

Interface member implemented by classes that no code uses through the interface.

Flags methods declared on an internal interface that has concrete implementing classes when no code anywhere (production or tests) invokes that member through the interface (or a sub-interface). When no member of the interface is used through the interface at all, the rule reports the interface itself. Implementing classes may still call the member directly on concrete types: the contract is wider than its polymorphic use.

```text
warning[unused-contract-member]: contract member `Store.flush` is never used through `Store`
 --> src/main/java/com/example/Store.java:5:10
  |
 5 |     void flush();
  |          ^^^^^
  = evidence: implemented by DiskStore, MemoryStore, but no call site (tests included) invokes `flush` through `Store`
  = evidence: implementations may still call `flush` directly on concrete classes
  = fix: remove `flush` from `Store` (keep it on concrete classes if still needed)
  = legit if: external callers or reflection depend on `flush` on `Store` — suppress with `// jakiri-ignore[unused-contract-member]: <reason>`
```

## When it stays silent

- Published library APIs and JPMS-exported interfaces.
- Interfaces with no concrete implementing classes (e.g. proxy-only interfaces like Spring Data/Feign).
- Interfaces mocked in tests (`Mockito.mock`, `@Mock`, `Proxy.newProxyInstance`) or serialized with Jackson/Gson annotations.
- Members inherited from an external super-interface (such as `AutoCloseable.close` or `Runnable.run`) or a project super-interface whose member is used through that super-interface.
- Members called through the interface, a sub-interface, or via a method reference (`Store::flush`).

## When the finding is wrong

```java
// jakiri-ignore[unused-contract-member]: invoked reflectively by plugin bridge
void flush();
```

Use `// jakiri-ignore-file[unused-contract-member]: <reason>` to suppress the rule for an entire file.

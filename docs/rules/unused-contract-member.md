# unused-contract-member

**Profile:** experimental · **Severity:** warning · **Category:** Overwide interfaces

Method on an internal interface with concrete implementations that no code (production or tests) ever invokes through the interface or a sub-interface. When no member of the interface is called polymorphically, reports the interface itself.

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

## Fix

Remove the member from the interface (keep it on concrete classes if callers invoke it there directly).

## When it stays silent

- Published library APIs and JPMS-exported interfaces.
- Proxy-only interfaces with 0 concrete implementations (e.g. Spring Data, Feign).
- Interfaces mocked in tests (`Mockito.mock`, `@Mock`, `Proxy.newProxyInstance`) or annotated for Jackson/Gson serialization.
- Members inherited from an external super-interface (`AutoCloseable.close`, `Runnable.run`) or a project super-interface whose member is used polymorphically.
- Members invoked through the interface, a sub-interface, or a method reference (`Store::flush`).

## Suppression

```java
// jakiri-ignore[unused-contract-member]: invoked reflectively by plugin bridge
void flush();
```

Also supports `// jakiri-ignore-file[unused-contract-member]: <reason>` and `@SuppressWarnings("jakiri:unused-contract-member")` with an adjacent `// <reason>` comment.

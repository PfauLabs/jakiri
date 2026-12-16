# pass-through-layer

**Profile:** experimental · **Severity:** warning · **Category:** Hollow layers

Concrete, undecorated internal class with at least 3 non-private instance methods where ≥ 70% only forward arguments unchanged to the same internal project field.

```text
warning[pass-through-layer]: `com.example.UserService` is a pass-through layer over `UserRepo`
 --> src/main/java/com/example/UserService.java:3:7
  |
 3 | class UserService {
  |       ^^^^^^^^^^^
  = evidence: 3 of its 3 non-private instance methods only forward to field `repo` (`com.example.UserRepo`) unchanged
  = evidence: forwards `find` -> `UserRepo.find`, `save` -> `UserRepo.save`, `delete` -> `UserRepo.delete`
  = fix: have callers use `UserRepo` directly and delete `UserService`, or add real behavior such as validation, caching, or error mapping
  = legit if: `UserService` is an intentional architectural boundary callers must go through — suppress with `// jakiri-ignore[pass-through-layer]: <reason>`
```

## Fix

Have callers use the underlying dependency directly and delete the wrapper class, or move real behavior (validation, caching, error mapping) into it.

## When it stays silent

- Fewer than 3 non-private instance methods, or fewer than 70% forwarding unchanged (`@Override`/inherited methods stay in the denominator and never count as forwarders).
- Classes implementing an interface or extending a base class.
- Classes carrying framework annotations (`@Service`, `@Component`, `@RestController`, `@Transactional`, etc.).
- Wrappers around external library types or specialized generic fields (`Repo<User>`).
- Published library API facades.

## Suppression

```java
// jakiri-ignore[pass-through-layer]: explicit module boundary between web and persistence
class UserService { ... }
```

Also supports `// jakiri-ignore-file[pass-through-layer]: <reason>` and `@SuppressWarnings("jakiri:pass-through-layer")` with an adjacent `// <reason>` comment.

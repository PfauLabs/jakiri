# pass-through-layer

**Profile:** experimental · **Severity:** warning · **Category:** Hollow layers

Concrete class whose public methods mostly forward unchanged to a single internal dependency.

Flags concrete, non-API, undecorated production classes with at least 3 non-private instance methods where at least 70% of those methods only forward their arguments unchanged to the same internal project field. Inherited and `@Override` methods remain in the denominator and never count as forwarders, so adapting an interface or superclass stays silent.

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

## When it stays silent

- Fewer than 3 non-private instance methods, or fewer than 70% forwarding unchanged.
- Classes implementing an interface or extending a base class (contract adapters).
- Classes carrying framework annotations (such as `@Service`, `@Component`, `@RestController`, `@Transactional`).
- Classes wrapping an external library type (anti-corruption layer) or specializing a generic dependency field (`Repo<User>`).
- Published library API facades.

## When the finding is wrong

```java
// jakiri-ignore[pass-through-layer]: explicit module boundary between web and persistence
class UserService { ... }
```

Use `// jakiri-ignore-file[pass-through-layer]: <reason>` to suppress the rule for an entire file.

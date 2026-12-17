# lombok-constructor

**Profile:** lombok · **Severity:** warning · **Category:** Lombok

Hand-written pure field-assignment or empty constructors in Lombok-enabled modules that can be replaced with `@RequiredArgsConstructor`, `@AllArgsConstructor`, or `@NoArgsConstructor`.

```text
warning[lombok-constructor]: hand-written constructor in `com.example.OrderService` can be replaced with Lombok `@RequiredArgsConstructor`
 --> src/main/java/com/example/OrderService.java:7:12
  |
7 |     public OrderService(OrderRepo repo, Clock clock) {
  |            ^^^^^^^^^^^^
  = evidence: assigns all 2 uninitialized final/@NonNull field(s) in declaration order
  = evidence: no constructor/parameter annotations, validation logic, or `super(...)` delegation
  = fix: annotate `OrderService` with `@RequiredArgsConstructor` and delete the hand-written constructor
  = legit if: explicit constructor is required for Javadoc, parameter names/annotations, or DI tooling — suppress with `// jakiri-ignore[lombok-constructor]: <reason>`
```

## Fix

Annotate the class with `@RequiredArgsConstructor` (preferred whenever parameters match all uninitialized `final`/`@NonNull` fields in declaration order), `@AllArgsConstructor`, or `@NoArgsConstructor` (with `access = AccessLevel.<VIS>` for non-public constructors), and delete the hand-written constructor.

## When it stays silent

- Modules without Lombok on the annotation processor path.
- Classes already handled by `class-could-be-record`, `lombok-utility-class`, or `lombok-data-class`, or already carrying the matching Lombok constructor annotation.
- Constructors with annotations (`@Inject`, `@Autowired`, `@JsonCreator`), annotated parameters (`@Qualifier`, `@JsonProperty`), `super(...)`/`this(...)` calls, validation, or custom logic.

## Suppression

```java
// jakiri-ignore[lombok-constructor]: explicit constructor carries public API Javadoc
public OrderService(OrderRepo repo, Clock clock) { ... }
```

Also supports `// jakiri-ignore-file[lombok-constructor]: <reason>` and `@SuppressWarnings("jakiri:lombok-constructor")` with an adjacent `// <reason>` comment.

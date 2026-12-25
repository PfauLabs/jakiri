# missing-modifying

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A method of a Spring Data JPA repository whose `@Query` is an `update`, `delete` or `insert`, but that has no `@Modifying`. Spring Data runs it as a `select`. That fails, but only when somebody calls the method for the first time.

```text
warning[missing-modifying]: `block` changes data without `@Modifying`, so each call throws an exception
 --> src/main/java/com/example/Users.java:14:9
   = evidence: Spring Data runs a `@Query` as a `select` unless `@Modifying` says otherwise
   = evidence: nothing checks that before the first call
   = fix: put `@Modifying` on the method, and call it in a transaction
   = legit if: nothing calls the method — suppress with `// jakiri-ignore[missing-modifying]: <reason>`
```

## Fix

```java
@Modifying
@Query("update User u set u.active = false where u.id = :id")
int block(long id);
```

**Autofix:** `jakiri fix` adds the annotation.

## When it stays silent

- The statement returns rows (`returning`).

## Suppression

```java
// jakiri-ignore[missing-modifying]: replaced by the import job
@Query("delete from User u")
```

Also supports `// jakiri-ignore-file[missing-modifying]: <reason>` and `@SuppressWarnings("jakiri:missing-modifying")` with an adjacent `// <reason>` comment.

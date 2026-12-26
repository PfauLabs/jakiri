# secret-in-response

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A handler that returns a class with a password in it. Every property with a getter ends up in the JSON, so the hash of the password, or the password itself, goes to the client.

It happens when the entity from the database is returned as it is.

```text
warning[secret-in-response]: `Account.password` is sent to the client
 --> src/main/java/com/example/Account.java:14:24
   = evidence: the handler `Accounts.list` returns a `Account` (src/main/java/com/example/Accounts.java:21:26)
   = evidence: every property with a getter ends up in the JSON
   = fix: return a class without the secret, or put `@JsonProperty(access = WRITE_ONLY)` on the field
   = legit if: the client has to get this secret — suppress with `// jakiri-ignore[secret-in-response]: <reason>`
```

## Fix

```java
record AccountView(long id, String name) {}
```

**Autofix:** `jakiri fix` puts `@JsonProperty(access = JsonProperty.Access.WRITE_ONLY)` on the field.

## When it stays silent

- The name of the class says that it shows a new secret once, such as `PasswordResetResult`, `UserWithPassword`, `ApiTokenCreated` or `NewClientSecretResponse`.
- The field has `@JsonIgnore`, `WRITE_ONLY` or the like.
- The handler, or a method that it calls, sets the field to something else first.
- The field is a token or a key, which clients often ask for.

## Suppression

```java
// jakiri-ignore[secret-in-response]: shown once, right after it was made
private String password;
```

Also supports `// jakiri-ignore-file[secret-in-response]: <reason>` and `@SuppressWarnings("jakiri:secret-in-response")` with an adjacent `// <reason>` comment.

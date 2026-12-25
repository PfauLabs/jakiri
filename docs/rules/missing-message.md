# missing-message

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A key that the code gives to a `MessageSource` and that no `.properties` file has. `getMessage` then throws `NoSuchMessageException`. Often this is the text for an error that nobody has tried out, so the visitor sees a broken page instead.

```text
warning[missing-message]: no file has the message `mail.wrong`, so this throws `NoSuchMessageException`
 --> src/main/java/com/example/Accounts.java:38:47
   = evidence: `MessageSource.getMessage` gets the key through `Texts.translate`
   = evidence: nothing looks for the file before somebody asks for it
   = fix: add the key to `messages.properties`
   = legit if: the file comes from somewhere else — suppress with `// jakiri-ignore[missing-message]: <reason>`
```

## Fix

```properties
mail.wrong=This is not a mail address.
```

## When it stays silent

- The call has a text for the case that the key is missing, or the code catches the exception.
- The key is put together from parts.
- The program has a `MessageSource` of its own.
- None of the keys in the code is in a file, so the messages come from somewhere else.

## Suppression

```java
// jakiri-ignore[missing-message]: the customer adds this text
return texts.translate("mail.wrong");
```

Also supports `// jakiri-ignore-file[missing-message]: <reason>` and `@SuppressWarnings("jakiri:missing-message")` with an adjacent `// <reason>` comment.

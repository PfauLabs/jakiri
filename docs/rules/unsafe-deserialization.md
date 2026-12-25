# unsafe-deserialization

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Data from a request that `ObjectInputStream`, `XMLDecoder` or XStream turns into objects. The data says which classes that are, and with some libraries on the classpath that is enough to run commands on the server.

```text
warning[unsafe-deserialization]: `state` chooses which classes are created here, and some of them run commands
 --> src/main/java/com/example/Sessions.java:24:23
   = evidence: `state` comes from the request to `Sessions.restore` (src/main/java/com/example/Sessions.java:21:5)
   = fix: read JSON into a class of your own, or set an `ObjectInputFilter` with the classes that you expect
   = legit if: only people who may do this anyway can get here — suppress with `// jakiri-ignore[unsafe-deserialization]: <reason>`
```

## Fix

```java
var state = json.readValue(text, State.class);
```

If it has to be this format, say which classes may come:

```java
in.setObjectInputFilter(ObjectInputFilter.Config.createFilter("com.example.State;!*"));
```

## When it stays silent

- The stream has an `ObjectInputFilter`, or XStream a list of allowed types.
- Nothing shows that the data comes from outside.

## Suppression

```java
// jakiri-ignore[unsafe-deserialization]: the client is our own and signs the data
new ObjectInputStream(request.getInputStream())
```

Also supports `// jakiri-ignore-file[unsafe-deserialization]: <reason>` and `@SuppressWarnings("jakiri:unsafe-deserialization")` with an adjacent `// <reason>` comment.

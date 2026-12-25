# xml-external-entities

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

XML from a request or an upload that goes into a parser with the settings that Java starts with. The document can name files of the server or addresses in its network, and the parser loads them into the result. This is known as XXE.

```text
warning[xml-external-entities]: `file` is read as XML that may name files of this server, which end up in the result
 --> src/main/java/com/example/Imports.java:26:16
   = evidence: `file` comes from the request to `Imports.upload` (src/main/java/com/example/Imports.java:20:5)
   = evidence: `Imports.upload` calls `Imports.read` (src/main/java/com/example/Imports.java:21:16)
   = fix: `factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)`
   = legit if: only people who may do this anyway can get here — suppress with `// jakiri-ignore[xml-external-entities]: <reason>`
```

## Fix

```java
var factory = DocumentBuilderFactory.newInstance();
factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
```

For `XMLInputFactory`, set `XMLInputFactory.SUPPORT_DTD` to `false`.

## When it stays silent

- The code around the parser turns off document types or external entities, or sets a resolver for them.
- Nothing shows that the document comes from outside.

## Suppression

```java
// jakiri-ignore[xml-external-entities]: only administrators can import
builder.parse(file.getInputStream());
```

Also supports `// jakiri-ignore-file[xml-external-entities]: <reason>` and `@SuppressWarnings("jakiri:xml-external-entities")` with an adjacent `// <reason>` comment.

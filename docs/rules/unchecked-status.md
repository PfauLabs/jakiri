# unchecked-status

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

The text of an HTTP response is used, and nothing looks at the status. `HttpClient.send` and OkHttp throw nothing when the server answers with 404 or 500. The code then takes the error page for the data it wanted, and fails later with a message about JSON, or not at all.

```text
warning[unchecked-status]: an error of the server is taken for a normal answer, since nothing looks at the status
 --> src/main/java/com/example/Rates.java:22:33
   = evidence: `HttpClient.send` throws nothing for 404 or 500 (src/main/java/com/example/Rates.java:21:24)
   = evidence: `HttpResponse.body` then takes the text of the error page
   = fix: check `statusCode()` before you use the body
   = legit if: errors have the same format — suppress with `// jakiri-ignore[unchecked-status]: <reason>`
```

## Fix

```java
if (response.statusCode() != 200) {
    throw new IOException("the server answered with " + response.statusCode());
}
```

## When it stays silent

- A method that gets the response, or the one that asked for it, looks at the status.
- The code has a `BodyHandler` of its own.
- Nobody uses the text.

## Suppression

```java
// jakiri-ignore[unchecked-status]: the server puts errors into the same JSON
return json.readValue(response.body(), Answer.class);
```

Also supports `// jakiri-ignore-file[unchecked-status]: <reason>` and `@SuppressWarnings("jakiri:unchecked-status")` with an adjacent `// <reason>` comment.
